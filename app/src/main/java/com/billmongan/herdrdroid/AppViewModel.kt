package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.ui.armRawAnswerIfRefusal
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.board.BoardEndpoint
import com.billmongan.herdrdroid.board.BoardFailure
import com.billmongan.herdrdroid.board.BoardProbeRetry
import com.billmongan.herdrdroid.board.BoardStore
import com.billmongan.herdrdroid.board.BoardSetup
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.board.BoardSetupStatus
import com.billmongan.herdrdroid.board.boardSetupStillOffered
import com.billmongan.herdrdroid.board.boardSetupBundle
import com.billmongan.herdrdroid.diag.BenchCheck
import com.billmongan.herdrdroid.diag.BenchDraft
import com.billmongan.herdrdroid.diag.BenchFailure
import com.billmongan.herdrdroid.diag.BenchMatch
import com.billmongan.herdrdroid.diag.benchCardDraft
import com.billmongan.herdrdroid.diag.findBenchCard
import com.billmongan.herdrdroid.diag.parseBenchFailures
import com.billmongan.herdrdroid.diag.safeBenchEvidence
import com.billmongan.herdrdroid.herdr.HermesTelegramPrompt
import com.billmongan.herdrdroid.herdr.HermesTelegramScreen
import com.billmongan.herdrdroid.herdr.bindKey
import com.billmongan.herdrdroid.herdr.KeyBind
import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.SecretTarget
import com.billmongan.herdrdroid.herdr.DraftStash
import com.billmongan.herdrdroid.herdr.HerdrDraftStashPort
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.LostEnter
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.hasNativeClaudeChatAnswer
import com.billmongan.herdrdroid.herdr.withKeyRebind
import com.billmongan.herdrdroid.herdr.KeyRebindRefused
import com.billmongan.herdrdroid.herdr.sameKeyOccupant
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.herdr.maskClaudeWriteIn
import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.PromptRelay
import com.billmongan.herdrdroid.herdr.tmpEntries
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpOpener
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.TmpProbeStore
import com.billmongan.herdrdroid.herdr.closeTmp
import com.billmongan.herdrdroid.herdr.tmpStatusGone
import com.billmongan.herdrdroid.board.BoardDetail

import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.withRead
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.AgentExit
import com.billmongan.herdrdroid.herdr.AgentExitBanner
import com.billmongan.herdrdroid.herdr.DirEntry
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.PaneClose
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.transcript.lastReply
import com.billmongan.herdrdroid.transcript.toMarkdown
import com.billmongan.herdrdroid.herdr.clippedDialogReview
import com.billmongan.herdrdroid.herdr.completeClippedDialog
import com.billmongan.herdrdroid.herdr.isClippedDialogViewport
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.activePiQuestion
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.backgroundSupport
import com.billmongan.herdrdroid.herdr.openCodeBackgroundDrawer
import com.billmongan.herdrdroid.herdr.openCodePermissionRan
import com.billmongan.herdrdroid.herdr.openCodeEmptyComposer
import com.billmongan.herdrdroid.herdr.DRAFT_NOT_OFFERED
import com.billmongan.herdrdroid.herdr.PANE_NOT_LISTED
import com.billmongan.herdrdroid.herdr.RefusalPolicy
import com.billmongan.herdrdroid.herdr.SendAnyway
import com.billmongan.herdrdroid.herdr.SendAnywayAsk
import com.billmongan.herdrdroid.herdr.draftUncertainTitle
import com.billmongan.herdrdroid.herdr.harnessChanged
import com.billmongan.herdrdroid.herdr.occupantReading
import com.billmongan.herdrdroid.herdr.offerQueuedAnyway
import com.billmongan.herdrdroid.herdr.otherHarness
import com.billmongan.herdrdroid.herdr.stopOtherAgentTitle
import com.billmongan.herdrdroid.herdr.VOICE_QUEUED
import com.billmongan.herdrdroid.herdr.VOICE_REFUSED
import com.billmongan.herdrdroid.herdr.VOICE_DRAFT
import com.billmongan.herdrdroid.herdr.VOICE_NO_IDENTITY
import com.billmongan.herdrdroid.herdr.LocalPromptSend
import com.billmongan.herdrdroid.herdr.openCodeSessionComposerEmpty
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.hermes.HermesChat
import com.billmongan.herdrdroid.hermes.deliverTo
import com.billmongan.herdrdroid.hermes.HermesGateway
import com.billmongan.herdrdroid.hermes.HermesGatewayPromptObserver
import com.billmongan.herdrdroid.hermes.answerGatewayPromptFromCard
import com.billmongan.herdrdroid.hermes.HermesLiveState
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import com.billmongan.herdrdroid.hermes.readOnly
import com.billmongan.herdrdroid.questions.bangCardsWaiting
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.GatewayPrompt
import com.billmongan.herdrdroid.questions.HERMES_PROMPT_ACTIVITY_MAX
import com.billmongan.herdrdroid.questions.HermesPromptActivity
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.questions.HermesPromptOpenTokens
import com.billmongan.herdrdroid.questions.HermesQuestionWatch
import com.billmongan.herdrdroid.questions.hermesPromptAlerts
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.recommendedChoice
import com.billmongan.herdrdroid.questions.mergeHermesPromptCards
import com.billmongan.herdrdroid.notify.AppBus
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.notify.notificationAnswerStillFits
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.ui.DarkPalette
import com.billmongan.herdrdroid.ui.paneAttention
import com.billmongan.herdrdroid.ui.pendingMessagePaneIds
import androidx.compose.runtime.mutableStateMapOf
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.NeedsYouCadence
import com.billmongan.herdrdroid.herdr.detectBackend
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.isMissingPane
import com.billmongan.herdrdroid.herdr.terminalUnavailable
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.recoverPaneRead
import com.billmongan.herdrdroid.herdr.QuotaProfile
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.resetsInZone
import com.billmongan.herdrdroid.herdr.current
import com.billmongan.herdrdroid.herdr.withNewest
import com.billmongan.herdrdroid.herdr.UsageOverlay
import com.billmongan.herdrdroid.herdr.dismissUsageOverlay
import com.billmongan.herdrdroid.herdr.dismissibleUsageFrame
import com.billmongan.herdrdroid.herdr.hermesUsageEnd
import com.billmongan.herdrdroid.herdr.hermesUsageWaiting
import com.billmongan.herdrdroid.herdr.PaneWarningResult
import com.billmongan.herdrdroid.herdr.paneWarningCount
import com.billmongan.herdrdroid.herdr.hasVisiblePaneWarnings
import com.billmongan.herdrdroid.herdr.visiblePaneWarnings
import com.billmongan.herdrdroid.herdr.paneWarningGuidance
import com.billmongan.herdrdroid.herdr.paneWarningCommand
import com.billmongan.herdrdroid.herdr.DeliveryUncertain
import com.billmongan.herdrdroid.herdr.footerModel
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.codexHooksBrowserPassive
import com.billmongan.herdrdroid.herdr.RelayResult
import com.billmongan.herdrdroid.herdr.RelayRefusal
import com.billmongan.herdrdroid.herdr.idleForRelay
import com.billmongan.herdrdroid.herdr.takesInputDuringBackgroundWork
import com.billmongan.herdrdroid.herdr.StepPermit
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.hasStableOccupant
import com.billmongan.herdrdroid.herdr.sameOccupant
import com.billmongan.herdrdroid.herdr.sameWorkIdentity
import com.billmongan.herdrdroid.herdr.policyPluginInstalled
import com.billmongan.herdrdroid.herdr.policyPropose
import com.billmongan.herdrdroid.herdr.renameSession
import com.billmongan.herdrdroid.store.Pins
import com.billmongan.herdrdroid.quota.readQuotaReport
import com.billmongan.herdrdroid.ssh.AuthRejected
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.HostKeyChanged
import com.billmongan.herdrdroid.ssh.KeySource
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.ssh.authorizedKeysLine
import com.billmongan.herdrdroid.ssh.readKeyFile
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import com.billmongan.herdrdroid.store.SshKeyVault
import com.billmongan.herdrdroid.ui.ReadingFont
import com.billmongan.herdrdroid.ui.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A tap the user made while the link was down, sent in order once it is back. */
private class Queued(
    val paneId: String?,
    val label: String,
    val pendingId: Long?,
    val dispatchKey: Pair<String, String>?,
    val run: suspend (Herdr) -> Unit,
    /** The server open when it was tapped (2.1.1, Grok's RC review M1): it never runs on another one. */
    val serverId: String? = null,
    /** 2.2.17: a model-pick step is dropped, never queued for a replay, when the link is down. */
    val ephemeral: Boolean = false,
    /** 2.2.17: runs when an ephemeral send is dropped before q.run executes, so its step ends at once. */
    val dropped: (() -> Unit)? = null,
)

/** What a terminal key or text says when no verified read stands behind it. */
internal const val TERMINAL_INPUT_REFUSAL = "Couldn't send terminal input: wait for a verified read and try again."
/** A key bar tap refused because the card on screen has no verified read behind it (not the generic refusal above). */
internal const val ARROW_UNVERIFIED_CARD_REFUSAL = "Couldn't send the key: the card on screen has no verified read yet. Wait for a refresh and try again."
/** A Claude Code input view switch refused because the screen changed under it. */
internal const val VIEW_SWITCH_REFUSAL = "Couldn't switch view: the screen changed; try again."
/** The same refusal when the pane's last read failed, so the user is not told to wait for a read that came back with a problem. */
internal const val ARROW_FAILED_READ_REFUSAL = "Couldn't send the key: the last read of this pane failed, so the card on screen can't be checked. Try again once the pane reads."
/** 2.1.4: how often the cross-server notice loop looks for agents to tell. */
private const val NOTICE_TICK_MS = 30_000L
/** 2.2.15: how long after a card's keys its receipt reads the screen, and the gap before the read that confirms it settled. */
private const val SUBMIT_RECEIPT_MS = 700L
private const val SUBMIT_STABLE_MS = 400L

class AppViewModel internal constructor(
    app: Application,
    // Keep all adapter work in this scope; recheck cancellation at the final submission boundary.
    // Cancellation drops pending work but cannot recall input already submitted to a destination.
    private val runAgentMessagingSession: (suspend (CoroutineScope) -> Unit)?,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, null)

    internal val store = ServerStore(app)
    internal val prefs = AppPrefs(app)

    /** 2.1.4: the in-app update check, the prompt and the install (Settings, Updates). */
    val updates = com.billmongan.herdrdroid.update.Updater(
        com.billmongan.herdrdroid.update.AppUpdatePrefs(app),
        com.billmongan.herdrdroid.update.OkUpdateHttp(),
        com.billmongan.herdrdroid.update.AndroidUpdatePlatform(app),
        viewModelScope,
        app.cacheDir,
    )
    var agentMessagingEnabled by mutableStateOf(prefs.agentMessagingEnabled)
        private set

    private val policyProposers = mutableMapOf<String, Pair<Any, com.billmongan.herdrdroid.questions.PluginPolicyProposer>>()

    /** hd2217-always-allow: cached plugin proposer per server+connection, or null when disconnected. */
    fun policyProposerFor(serverId: String): com.billmongan.herdrdroid.questions.PluginPolicyProposer? {
        val client = clientFor(serverId) ?: return null
        val connection = client.connectionIdentity ?: return null
        policyProposers[serverId]?.let { (conn, prop) -> if (conn === connection) return prop }
        val prop = com.billmongan.herdrdroid.questions.PluginPolicyProposer(exec = object : com.billmongan.herdrdroid.questions.PolicyExec {
            override suspend fun installed(): Boolean = client.policyPluginInstalled(connection)
            override suspend fun invoke(command: String, stdin: ByteArray): String =
                client.policyPropose(connection, stdin)
        })
        policyProposers[serverId] = connection to prop
        return prop
    }

    /** Active (non-done) board card owned by [paneLabel] on [serverId], or blank when none is cached. */
    internal fun activeCardForPane(serverId: String, paneLabel: String): String {
        val label = paneLabel.trim().lowercase()
        if (label.isEmpty()) return ""
        val cards = boardStore.state.value[serverId]?.cards?.values ?: return ""
        return cards.firstOrNull { c -> c.status != "done" && c.owner.trim().lowercase() == label }?.id.orEmpty()
    }

    fun changeAgentMessaging(on: Boolean) {
        // Turned on in this version, next to the setting that says messages go without asking: nothing more to tell.
        if (on && !agentMessagingEnabled && !prefs.askBeforeAgentMessagesChosen) changeAskBeforeAgentMessages(askBeforeAgentMessages)
        agentMessagingEnabled = on
        updateAgentMessagingSession()
        prefs.agentMessagingEnabled = on
    }

    /** 2.1.4: "Tell agents about cross-server messaging". It only acts while cross-server messaging is on. */
    var crossServerNotice by mutableStateOf(prefs.crossServerNotice)
        private set

    /** 2.1.4: "Skip agents at or above X% of quota" for the notice; 100 never skips. */
    var crossServerNoticeQuota by mutableStateOf(
        com.billmongan.herdrdroid.herdr.CrossServerNotice.clampThreshold(prefs.crossServerNoticeQuota))
        private set

    fun changeCrossServerNotice(on: Boolean) {
        crossServerNotice = on
        prefs.crossServerNotice = on
        updateNoticeLoop()
    }

    /**
     * 2.2.19: "Ask before
     * delivering agent messages". Off by default: a checked agent message is delivered without a
     * Yes/No question. On brings the 2.2.0 question back. Agents are told again either way.
     */
    var askBeforeAgentMessages by mutableStateOf(prefs.askBeforeAgentMessages)
        private set

    /**
     * 2.2.19: cross-server messaging was on before this version, whose default stops its Yes/No question, and
     * the user hasn't been told: a banner says so, with no dialog, until it is answered or the setting is changed.
     */
    var agentMessagesDefaultUntold by mutableStateOf(prefs.agentMessagingEnabled && !prefs.askBeforeAgentMessagesChosen)
        private set

    fun changeAskBeforeAgentMessages(on: Boolean) {
        agentMessagesDefaultUntold = false
        askBeforeAgentMessages = on
        prefs.askBeforeAgentMessages = on
    }

    fun changeCrossServerNoticeQuota(percent: Int) {
        val v = com.billmongan.herdrdroid.herdr.CrossServerNotice.clampThreshold(percent)
        crossServerNoticeQuota = v
        prefs.crossServerNoticeQuota = v
    }

    private val chatVisit = com.billmongan.herdrdroid.voice.SelectedChatVisit()

    /**
     * The screen the server list was opened from while a server is open (2.1.3). Back and the
     * list's back arrow return there. It is kept while the user edits a server or opens Settings
     * from the list, and dropped as soon as they go anywhere else.
     */
    private var serversOrigin by mutableStateOf<Screen?>(null)
    private var currentScreen by mutableStateOf<Screen>(Screen.Servers)
    var screen: Screen
        get() = currentScreen
        set(value) {
            if (currentScreen != value) {
                // 2.1.5: a card stays with its pane's chat; a send in flight stops at the next check.
                crossServerPermit?.revoke()
                openingPanePreview = null
                carriedAnswer = null
            }
            if (!inServersFlow(value)) serversOrigin = null
            chatVisit.navigate((currentScreen as? Screen.Agent)?.paneId, (value as? Screen.Agent)?.paneId)
            // 2.2.8: every way into or out of the Questions view starts a new visit of it, so its targets go stale.
            if ((currentScreen == Screen.Questions) != (value == Screen.Questions)) {
                questionsVisit++
                if (approveAllPending?.inQuestions == true) cancelApproveAll()
            }
            currentScreen = value
            screenServer = current?.id
        }
    /** The server [screen] was opened on: through a switch the old screen stays, and pane ids repeat across servers. */
    private var screenServer by mutableStateOf<String?>(null)
    var servers by mutableStateOf(store.all().sortedBy { it.label.lowercase() }.also {
        prefs.migrateSmallPackets(it, System.currentTimeMillis())
    })
        private set
    var current by mutableStateOf<Server?>(null)
        internal set

    /**
     * The server whose chat the agent screen shows (2.1.1). The screen is keyed by it with the pane
     * id, so the composer's text and other per-chat state never carry over to a pane with the same
     * id on another server. Unlike [current] it is not cleared for the moment a switch between
     * servers takes, so the screen is rebuilt once, for the new server.
     */
    var chatServerId by mutableStateOf<String?>(null)
        private set
    var connecting by mutableStateOf(false)
        private set

    /** A problem the user has to act on. Dropped connections never land here. */
    var error by mutableStateOf<String?>(null)
    var pendingHostKey by mutableStateOf<PendingHostKey?>(null)
        private set
    /** Set when the server turned down the key and a password is needed to go on. */
    var needPasswordFor by mutableStateOf<Server?>(null)

    var link by mutableStateOf(Link.CONNECTED)
        private set
    private var linkSince = System.currentTimeMillis()

    /** Changes [link] and logs why (2.2.5): opaque server tag, the states, a fixed reason word, timing. */
    private fun linkTo(to: Link, reason: String) {
        val now = System.currentTimeMillis()
        if (to != link) {
            com.billmongan.herdrdroid.diag.LinkDiag.transition(current?.id, link.name, to.name, reason, now - linkSince)
            linkSince = now
            warningRefresh?.cancel()
            warningBatch = null
            carriedAnswer = null
        }
        link = to
    }
    var linkProblem by mutableStateOf<String?>(null)
        private set

    /**
     * 2.2.6: the automatic small-packets fallback. Armed at each sign-in to a direct TCP server
     * with small packets off; a dropped link or a timed-out read soon after makes this session
     * reconnect once with a smaller MSS (see [com.billmongan.herdrdroid.ssh.SmallPacketFallback]).
     */
    private companion object SmallPacketWaits {
        /** The longest the fallback's reconnect waits for a send in flight (the send lane's own timeout is 30 s). */
        const val FALLBACK_SEND_WAIT_MS = 45_000L
        /** 2.2.7: how long after a network change the server lights are checked again (a VPN takes a moment to come up). */
        const val NETWORK_RECHECK_MS = 4_000L
    }
    // 2.2.7 (Bill: "have it kick in anytime we are disconnected"): no window after sign-in; any
    // unexpected drop or stall of the session's direct TCP link falls back, once per session.
    internal val smallPacketFallback = com.billmongan.herdrdroid.ssh.SmallPacketFallback(windowMs = Long.MAX_VALUE)
    internal var smallPacketClock: () -> Long = System::currentTimeMillis
    /** On a real failure of the open connection, switch the session and remember its network. */
    internal fun maybeSmallPacketFallback(e: Throwable?, failing: HerdrSsh?): Boolean {
        val server = current ?: return false
        val s = ssh ?: return false
        // Only the connection that failed, and only while it is still the open one: a read on the
        // server just left that fails after a switch never touches the new server (pre-review H1).
        if (failing == null || failing !== s) return false
        val reason = com.billmongan.herdrdroid.ssh.SmallPacketFallback.reasonFor(e) ?: return false
        val now = smallPacketClock()
        if (!smallPacketFallback.wouldFire(server.id, reason, now)) return false
        // A drop from a network change or from going to the background is not lossy Wi-Fi.
        val next = s.mssChoice()
        val previous = s.lastMssChoice
        val skip = when {
            previous?.mss != null -> previous.reason
            next.mss != null -> next.reason
            com.billmongan.herdrdroid.diag.NetworkWatch.changes != smallPacketFallback.armedNetChanges -> "network-change"
            !foreground -> "background"
            else -> null
        }
        if (skip != null) {
            // 2.2.7: a network change defers the fallback to the next connect on the new network
            // (armed again from now) rather than dropping it for the sign-in.
            if (skip == "network-change") deferToNextSignIn() else smallPacketFallback.disarm()
            com.billmongan.herdrdroid.diag.DiagLog.log("link", com.billmongan.herdrdroid.diag.LinkDiag.fallbackSkippedLine(server.id, skip, reason))
            return false
        }
        val mss = smallPacketFallback.fire(server.id, reason, now) ?: return false
        s.useSmallPackets(mss)
        // 2.2.7: the choice holds for this server's session: reconnects, the watcher and the status check use it too.
        sessionSmallPackets[server.id] = mss
        linkSession?.fallbackUsed = true
        com.billmongan.herdrdroid.diag.LinkDiag.fallback(server.id, reason, mss, smallPacketFallback.sinceArmed(now))
        prefs.rememberSmallPackets(server.id, (previous ?: next).net, mss, now)
        return true
    }

    /**
     * 2.2.7: the servers whose session fell back to small packets, server id to MSS. Until that
     * session ends (disconnect) or the phone's network changes. Later connects consult learning.
     */
    private val sessionSmallPackets = java.util.concurrent.ConcurrentHashMap<String, Int>()
    internal fun sessionMssFor(serverId: String): Int? = sessionSmallPackets[serverId]
    internal fun learnedMssFor(serverId: String, network: String): Int? =
        prefs.learnedSmallPacketMss(serverId, network, smallPacketClock())

    /**
     * 2.2.7: the network changed, so the fallback waits for the next successful sign-in on the new
     * network and is armed from then (pre-review M5: a connect or sign-in that fails right after a
     * change says nothing about packet size, and a drop caused by the change itself is not a stall).
     */
    private var rearmOnSignIn = false

    private fun deferToNextSignIn() {
        smallPacketFallback.disarm()
        rearmOnSignIn = true
    }

    /** A reconnect signed in on the new network: the fallback watches it from now, once. */
    internal fun rearmAfterSignIn() {
        if (!rearmOnSignIn) return
        rearmOnSignIn = false
        val server = current ?: return
        val sh = ssh ?: return
        smallPacketFallback.arm(server.id, !sh.overWebSocket && sh.activeMss == null && sh.lastMssChoice?.mss == null, smallPacketClock(),
            com.billmongan.herdrdroid.diag.NetworkWatch.changes)
    }

    private var networkRecheck: Job? = null

    /**
     * The phone's network changed. The session fallback ends and the next connection consults
     * learning for its network. The fallback is armed again when eligible, and the server
     * list's lights are checked again shortly instead of keeping a stale "Can't reach it".
     */
    internal fun onNetworkChanged(type: String) {
        if (sessionSmallPackets.isNotEmpty() || ssh?.lastMssChoice?.reason == com.billmongan.herdrdroid.ssh.MssChoice.FALLBACK) {
            sessionSmallPackets.clear()
            ssh?.clearSmallPackets()
            parked?.ssh?.clearSmallPackets()
            com.billmongan.herdrdroid.diag.DiagLog.log("link", "server=${com.billmongan.herdrdroid.diag.LinkDiag.serverTag(current?.id)} small-packets=reset reason=network-change net=$type")
        }
        deferToNextSignIn()
        networkRecheck?.cancel()
        if (type == "none") return
        networkRecheck = viewModelScope.launch {
            delay(NETWORK_RECHECK_MS)
            com.billmongan.herdrdroid.diag.DiagLog.log("check", "recheck reason=network-change net=$type")
            if (foreground && !locked) runCatching { checkServers() }
        }
    }

    /**
     * 2.2.7 (Bill's log: after the switch to cellular plus a VPN, the pane list read got no byte for
     * 26.5 s before the link was declared lost): a read on the open connection with no first byte
     * for [com.billmongan.herdrdroid.ssh.SmallPacketFallback.FIRST_BYTE_STALL_MS] after sign-in
     * falls back to small packets at once, with every fallback guard (this server's open
     * connection only, once per sign-in, never mid-send, never over a WebSocket).
     */
    internal fun onFirstByteStall(failing: HerdrSsh) {
        val h = herdr ?: return
        if (h.transport !== failing) return
        if (maybeSmallPacketFallback(com.billmongan.herdrdroid.ssh.FirstByteStall(), failing)) reconnectForFallback(h)
    }

    /**
     * 2.2.7: a server's light on the server list. While the open server's session is connected it
     * is shown from that session (its agents), whatever the last separate check found, so a
     * session that works is never listed as "Can't reach it".
     */
    fun healthFor(serverId: String): ServerHealth? {
        if (serverId == current?.id && herdr != null) {
            val at = serverHealth[serverId]?.at ?: 0L
            if (link != Link.CONNECTED) return ServerHealth(
                if (link == Link.RECONNECTING) Health.CHECKING else Health.DOWN,
                if (link == Link.RECONNECTING) linkProblem.orEmpty() else "Can't reach it", at,
            )
            val list = panes
            val need = list.count { it.status == Status.NEEDS_YOU && it.id !in paneDrafts }
            val w = list.count { it.status == Status.WORKING }
            return if (need > 0) ServerHealth(Health.NEEDS_YOU, "$need need you · $w working", at)
            else ServerHealth(Health.UP, if (w > 0) "Up · $w working" else "Up · agents idle", at)
        }
        return serverHealth[serverId]
    }

    /**
     * After a read timed out and the fallback fired: reconnect [h]'s connection with small packets,
     * but only once nothing is being sent on its send lane (pre-review M2), so a message or key
     * press in flight is never cut off. A send that outlives [FALLBACK_SEND_WAIT_MS] has passed its
     * own timeout and is treated as abandoned. Nothing happens if [h] is no longer the open server.
     * 2.2.7 (Codex's review): nor once the socket that stalled was replaced (a newer one in the same
     * client already uses small packets) or the phone's network changed while it waited (that
     * ends the session's small packets), so a newer connection is never cut for an older stall.
     */
    internal fun reconnectForFallback(h: Herdr) {
        val s = h.transport
        val stalled = s.connectionIdentity
        val net = com.billmongan.herdrdroid.diag.NetworkWatch.changes
        viewModelScope.launch {
            val start = System.currentTimeMillis()
            var waited = false
            while (s.sendsRunning > 0 && System.currentTimeMillis() - start < FALLBACK_SEND_WAIT_MS) {
                waited = true
                delay(100)
            }
            if (waited) com.billmongan.herdrdroid.diag.DiagLog.log("link",
                "server=${com.billmongan.herdrdroid.diag.LinkDiag.serverTag(current?.id)} fallback-reconnect waited_for_send=" +
                    (if (s.sendsRunning > 0) "abandoned" else "done") + " ms=${System.currentTimeMillis() - start}")
            if (herdr !== h) return@launch
            val skip = when {
                s.connectionIdentity !== stalled -> "connection-replaced"
                com.billmongan.herdrdroid.diag.NetworkWatch.changes != net -> "network-change"
                else -> null
            }
            if (skip != null) {
                com.billmongan.herdrdroid.diag.DiagLog.log("link",
                    "server=${com.billmongan.herdrdroid.diag.LinkDiag.serverTag(current?.id)} fallback-reconnect skipped reason=$skip")
                return@launch
            }
            linkLost(null, "small-packets-fallback")
        }
    }

    // ---- 2.2.6 link diagnostics ----------------------------------------------------------------

    /** 2.2.7: told on the main thread; the latest view model is the one listening. Kept for [onCleared]. */
    private val networkListener: (String, Int) -> Unit = { type, _ ->
        viewModelScope.launch(Dispatchers.Main) { onNetworkChanged(type) }
    }

    init {
        com.billmongan.herdrdroid.diag.NetworkWatch.start(app)
        com.billmongan.herdrdroid.diag.NetworkWatch.listener = networkListener
    }

    /** Counted from a sign-in to its disconnect, for the session summary line. */
    private var linkSession: com.billmongan.herdrdroid.diag.LinkStats.Session? = null
    /** Why the reconnects now running started (a fixed word), for the reconnect lines. */
    private var reconnectReason = "link-lost"

    private fun beginLinkSession(serverId: String) {
        endLinkSession("replaced")
        linkSession = com.billmongan.herdrdroid.diag.LinkStats.Session(serverId, System.currentTimeMillis(), com.billmongan.herdrdroid.diag.NetworkWatch.changes)
    }

    /** One summary line for the session that is ending, then it is forgotten. */
    private fun endLinkSession(why: String) {
        val session = linkSession ?: return
        linkSession = null
        val sh = ssh
        com.billmongan.herdrdroid.diag.DiagLog.log("link", com.billmongan.herdrdroid.diag.LinkStats.summaryLine(
            session, sh?.stalls?.get() ?: 0L, sh?.inbound?.bytes ?: 0L, com.billmongan.herdrdroid.diag.NetworkWatch.changes, System.currentTimeMillis(), why,
        ))
    }
    var queuedCount by mutableStateOf(0)
        private set

    /**
     * 2.2.17: when each pane last changed (status or screen), for the drawer's last-activity
     * line. Client-side per server session; the first poll of a pane only takes its baseline,
     * so nothing shows until a change has been seen. [lastActivityVersion] moves when a stamp
     * does, so the drawer re-reads the labels.
     */
    private val lastActivity = com.billmongan.herdrdroid.herdr.LastActivityTracker { System.currentTimeMillis() }
    var lastActivityVersion by mutableStateOf(0)
        private set

    private fun noteLastActivity(serverId: String, list: List<Pane>, hashes: Map<String, String>, complete: Boolean = true) {
        if (lastActivity.observeAll(serverId, list, hashes, complete)) lastActivityVersion++
    }

    /** "active 4m ago" / "idle 2h ago" for a drawer row, or null while its last change is unknown. */
    fun lastActivityText(serverId: String, pane: Pane, nowMs: Long = System.currentTimeMillis(), shownStatus: Status = pane.status): String? =
        com.billmongan.herdrdroid.herdr.lastActivityText(shownStatus, lastActivity.at(serverId, pane.id), nowMs)

    internal val coordinatorSync = com.billmongan.herdrdroid.cogload.CoordinatorSync(this)
    var panes by mutableStateOf<List<Pane>>(emptyList())
        internal set
    var previews by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** 2.2.15: panes whose input box holds unsent text, from the same reads (the list's Draft status). */
    var paneDrafts by mutableStateOf<Set<String>>(emptySet())
        internal set
    /** 2.2.17: panes herdr calls working whose screen has not changed for 10 minutes. */
    var stalePanes by mutableStateOf<Set<String>>(emptySet())
        private set
    /** 2.2.16: per-server panes with a stuck unsent composer draft for server-list attention state. */
    var serverPaneDrafts by mutableStateOf<Map<String, Set<String>>>(emptyMap())
        internal set
    /** The active model in each pane: read from the agent's footer, or for Claude from /status. */
    var models by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** Reasoning effort read by command where the footer has none (Claude, Hermes). */
    var efforts by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Models seen in this agent's panes, now and before (newest first), for the model menu. */
    fun knownModels(agent: String?): List<String> = knownModelsForAgent(agent, prefs.seenModels, panes, models)

    private fun noteModels() { mergeSeenModelsJson(prefs.seenModels, panes, models)?.let { prefs.seenModels = it } }

    /** The model line for a card: the model, plus the effort when it isn't already part of it. */
    fun modelLine(paneId: String): String? = formatModelLine(models[paneId], efforts[paneId])
    var paneText by mutableStateOf("")
        private set
    /** When the successful read that produced [paneText] happened (epoch millis); 0 when none. */
    var paneTextAt by mutableLongStateOf(0L)
        private set
    /** The pane [paneText] was read from: a read still on its way when you switch agents is dropped. */
    var paneTextPane by mutableStateOf<String?>(null)
        private set
    internal fun recordPaneRead(text: String, paneId: String) {
        paneText = text
        paneTextAt = System.currentTimeMillis()
        paneTextPane = paneId
    }

    internal var paneTextTarget by mutableStateOf<CardTarget?>(null)
        internal set
    internal var openCodeComposerTarget by mutableStateOf<CardTarget?>(null)
    internal var codexSteeringTarget by mutableStateOf<CardTarget?>(null)
    internal var codexActivityTarget by mutableStateOf<CardTarget?>(null)
    internal var piLiveQuestion by mutableStateOf<Prompt?>(null)
    /**
     * A draft typed in the open pane's input box at the computer, read from its live screen (2.1.0).
     * [actionable]: the draft's end shows and the pane reports who is in it, so Send draft can be offered.
     */
    internal data class PaneDraftShown(
        val target: CardTarget, val text: String, val actionable: Boolean, val clearable: Boolean,
        /** Why Send draft is off now ([com.billmongan.herdrdroid.herdr.draftSendBlock]), or null. */
        val sendNote: String? = null,
        /** True only while a verified draft is retained display-only beneath an active question. */
        val heldByQuestion: Boolean = false,
        /** 2.2.20: a Muse draft that is a paste label typed as plain text. */
        val literalLabel: Boolean = false,
    )
    internal var paneDraftShown by mutableStateOf<PaneDraftShown?>(null)

    /** The draft card for the open server only (2.1.1): the same pane id on another server is another pane. */
    internal var paneDraft: PaneDraftShown?
        get() = paneDraftShown?.takeIf { it.target.server == current?.id }
        internal set(value) { paneDraftShown = value }
    /** "send" or "clear" while a draft action runs, per (server, pane). */
    internal var draftActions by mutableStateOf<Map<Pair<String, String>, String>>(emptyMap())
    fun paneDraftBusy(paneId: String): String? = current?.id?.let { draftActions[it to paneId] }
    /**
     * The last styled verdict and what it was read for (2.1.0): the pane, the input line on the plain
     * read, the occupant, the visit and the connection. The live screen is read again only when one
     * of them changes, so a pane showing a placeholder costs one extra read, not one per poll.
     */
    internal var draftReadFor: List<Any?>? = null
    internal data class HermesUsageRead(val target: CardTarget, val composerReady: Boolean)
    internal var hermesUsageRead by mutableStateOf<HermesUsageRead?>(null)
    /** The last message sent from this phone: the server, the pane and the text (2.1.1: with its server). */
    private data class SentMark(val serverId: String?, val paneId: String, val text: String)
    private var lastSentMark by mutableStateOf<SentMark?>(null)

    /**
     * The last message sent to a pane of the open server, as (pane, text). Pane ids are not global
     * (2.1.1, from the 2.1.0 acceptance: a message sent to FixtureB's w1:p1 showed in FixtureA's
     * w1:p1 chat), so a message sent on another server is never shown here.
     */
    val lastSent: Pair<String, String>?
        get() = lastSentMark?.takeIf { it.serverId == current?.id }?.let { it.paneId to it.text }

    private fun markSent(serverId: String?, paneId: String, text: String) { lastSentMark = SentMark(serverId, paneId, text) }
    var lastSentAt by mutableStateOf(0L)
        private set

    // ---- The open pane's structured conversation ----------------------------------------------
    var transcriptItems by mutableStateOf<List<Item>>(emptyList())
        private set
    var transcriptState by mutableStateOf(TranscriptMode.UNKNOWN)
        private set
    var transcriptMore by mutableStateOf(false)
        private set
    var transcriptTitle by mutableStateOf<String?>(null)
        private set
    /** The open chat's item times on the computer's clock, by key (1.4.3: questions are placed by them). */
    var transcriptTimes by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    var transcriptLogTimes by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** When the app first saw each item of the open chat, on the computer's clock (1.4.3). */
    var transcriptSeen by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** The time shown on each item of the open chat with no time of its own (2.1.4, [Transcript.stampShown]). */
    var transcriptShown by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** The time each item of the open chat shows (2.1.4): its own where it has one, else the one the app gave it. */
    val chatTimes: Map<String, Long> get() = Transcript.shownTimes(transcriptLogTimes, transcriptShown)
    /** Each server's UTC offset in minutes, from its last read (2.1.4), for the times Grok draws on its screen. */
    private val hostTzs = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** The open server's UTC offset in minutes, or null before its first read. */
    fun hostTzMinutes(): Int? = current?.id?.let { hostTzs[it] }
    /**
     * Each server's phone clock minus its computer's clock, in ms (1.4.3): the smallest of the last
     * readings of (phone time a read arrived) minus (the computer's "now" in it), since the time a read
     * takes to arrive only ever adds to that difference (from review). Compose state, so a chat drawn
     * before the first reading is placed again once it arrives.
     */
    private val offsetSamples = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Long>>()
    var hostOffsets by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** The open server's clock offset, for placing questions (phone time) among chat items (computer time). */
    fun hostOffsetMs(): Long = current?.id?.let { hostOffsets[it] } ?: 0L
    private fun noteHostClock(r: com.billmongan.herdrdroid.transcript.TranscriptRead) {
        val sid = current?.id ?: return
        r.hostTz?.let { hostTzs[sid] = it }
        if (r.hostNow <= 0) return
        val q = offsetSamples.getOrPut(sid) { ArrayDeque() }
        val best = synchronized(q) {
            q.addLast(System.currentTimeMillis() - r.hostNow)
            while (q.size > 10) q.removeFirst()
            q.min()
        }
        if (hostOffsets[sid] != best) hostOffsets = hostOffsets + (sid to best)
    }
    internal var transcriptPane: String? = null
    internal val transcriptPaneId: String? get() = transcriptPane
    /** 2.2.15: "!" commands agents asked you to run (BangCards.kt). */
    internal val bangCards = getApplication<Application>().getSharedPreferences("run-cards", android.content.Context.MODE_PRIVATE).let { p ->
        com.billmongan.herdrdroid.questions.BangCardStore({ p.getString("marks", null) }) { p.edit().putString("marks", it).apply() }
    }
    private var transcriptCursor = ""
    internal val transcriptScript: ByteArray by lazy {
        getApplication<Application>().assets.open("transcript.py").use { it.readBytes() }
    }
    internal val paneStreamScript: ByteArray by lazy {
        getApplication<Application>().assets.open("pane_stream.py").use { it.readBytes() }
    }
    /** 2.2.20: every pane's last rows, kept current by one command while the app is in front (AppViewModelPaneStream.kt). */
    internal val paneReader = PaneReader()
    /** 2.2.20: where each pane's chat and terminal were left. */
    internal val viewPlaces = com.billmongan.herdrdroid.ui.ViewPlaces()
    /** True while a file picked in the message box is being copied to the computer. */
    var uploading by mutableStateOf(false)
        private set
    internal var hermes: HermesChat? = null

    var themeMode by mutableStateOf(runCatching { ThemeMode.valueOf(prefs.theme) }.getOrDefault(ThemeMode.SYSTEM))
        private set
    // Usage limits always show on the cards (Bill, 2026-11-12); the old switch is gone.
    var showQuotas by mutableStateOf(true)
        private set
    var readingFont by mutableStateOf(runCatching { ReadingFont.valueOf(prefs.readingFont) }.getOrDefault(ReadingFont.SANS))
        private set
    var showKeys by mutableStateOf(prefs.showKeys)
        private set
    /** 2.2.12: context-window use by tab label on the open server, refreshed with the usage checks. */
    var contextUse by mutableStateOf<Map<String, com.billmongan.herdrdroid.herdr.ContextReading>>(emptyMap())
        private set
    private var lastContextTry = 0L
    /** Title context, using the timestamp of the same read as the selected footer text. */
    internal fun contextFor(pane: Pane?, frame: TerminalFrame?, now: Long = System.currentTimeMillis()): com.billmongan.herdrdroid.herdr.ContextReading? {
        if (link != Link.CONNECTED || pane == null) return null
        // 2.2.13 (codex REREVIEW2213T 2a4346ab BLOCK 1): each source is judged with its own text, read time and read status
        // (the ordinary read's error never suppresses a good terminal frame), and the newest valid reading wins; the snapshot
        // is the fallback. Retained ordinary text is no longer preferred just because it is non-blank, and an old footer
        // from either source ages out like the snapshot does.
        val liveText = paneText.takeIf { paneTextPane == pane.id && it.isNotBlank() }
        val ordinary = liveText?.let {
            com.billmongan.herdrdroid.herdr.resolveContext(pane, contextUse, com.billmongan.herdrdroid.herdr.contextScreenEvidence(paneReadProblem, it), now, paneTextAt)
        }
        val terminal = frame?.takeIf { it.live.id == pane.id && it.text.isNotBlank() }?.let {
            com.billmongan.herdrdroid.herdr.resolveContext(pane, contextUse, it.text, now, it.capturedAt)
        }
        val snapshot = com.billmongan.herdrdroid.herdr.resolveContext(pane, contextUse, "", now, 0L)
        return listOfNotNull(ordinary, terminal, snapshot).maxByOrNull { it.at }
            ?.let { com.billmongan.herdrdroid.herdr.contextFresh(it, now) }
    }

    /** The latest usage reading for each kind of agent on the open server. */
    var quotas by mutableStateOf<Map<String, QuotaReading>>(emptyMap())
        private set

    private var ssh: HerdrSsh? = null
    @Volatile internal var herdr: Herdr? = null
    internal var foreground by mutableStateOf(true)
    /**
     * Whether the drawer is pulled out, behind [drawerOpen] (2.1.4). Declared here, before `init`,
     * because `init` reaches [ensureFleet], which reads it.
     */
    private var drawerShown by mutableStateOf(false)
    /** The app is in front (the screens' own loops read nothing while it isn't, 1.4.0). */
    val inFront: Boolean get() = foreground

    /** The phone's screen is on; the background loops slow down while it is off (1.4.0). */
    fun screenOn(): Boolean = runCatching {
        (getApplication<Application>().getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    }.getOrDefault(true)
    private var backgroundAt = 0L
    private var downSince = 0L
    private var reconnectJob: Job? = null
    private var quotaJob: Job? = null
    private val queue = ArrayDeque<Queued>()
    private val lastQuotaTry = mutableMapOf<String, Long>()
    /** When an agent's source last answered without a reading (no account, no report), by "server/agent". */
    private val lastQuotaEmpty = mutableMapOf<String, Long>()
    /** The connection whose usage round is running; a round left behind by a server switch holds up nothing. */
    private var quotaRunning: Herdr? = null
    /** What the round that waits behind the running one is to ask for; never more than one. */
    private var quotaNext: QuotaAsk? = null
    private var quotaReturnJob: Job? = null
    /** The server whose agents have all been asked for their usage once: nothing stands in for a figure before then. */
    private var quotasAsked by mutableStateOf<String?>(null)
    /** Duplicate explicit dismissals must not enqueue another key. */
    internal val dismissingUsage = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** When a background check last tried each agent ("server/agent"), read or not, so a screen with no limits on it isn't asked again every round. */
    private val backgroundTry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var textSizeJob: Job? = null

    // Reads go on in the background only while the user has alerts ("Watching") turned on.
    // A WebSocket server is read only while the app is in front: an open connection keeps it awake.
    internal val canPoll get() = herdr != null && (foreground || (watching && current?.overWebSocket != true)) && link == Link.CONNECTED

    // ---- Servers ----------------------------------------------------------------------------

    fun reloadServers() {
        servers = store.all().sortedBy { it.label.lowercase() }
    }

    /** The server list and the screens opened from it: a server's form, and Settings. */
    private fun inServersFlow(s: Screen) =
        s == Screen.Servers || s is Screen.EditServer || (s is Screen.Settings && s.back == Screen.Servers)

    /** Opens the server list (the drawer's "Servers…"), remembering where Back returns to. */
    fun openServers() {
        val from = screen
        screen = Screen.Servers
        if (!inServersFlow(from)) serversOrigin = from
    }

    /**
     * Where Back leaves the server list for: the screen it was opened from, or the main screen.
     * 2.2.7 (Bill: "when I hit the back button on my phone it's still exits the app back to the
     * desktop rather than going back to the app main screen"): never out of the app. With no
     * origin (the list shown at startup, after a disconnect or a failed connect, or for a locked
     * server) it is [mainScreen]: the open server's last agent, else [Screen.Home].
     */
    val serversBack: Screen
        get() {
            val from = serversOrigin
            return when {
                // The pane list is not the chat: Back from it goes to the chat's main screen too.
                from == null || from == Screen.Tabs -> mainScreen()
                from is Screen.Agent && (current == null || panes.none { it.id == from.paneId }) -> mainScreen()
                else -> from
            }
        }

    /** 2.2.7: the chat with the left drawer: the open server's last agent when it is still there, else [Screen.Home]. */
    internal fun mainScreen(): Screen {
        val last = prefs.lastAgent.orEmpty().split("|", limit = 2)
        val cur = current
        return if (cur != null && last.getOrNull(0) == cur.id && panes.any { it.id == last.getOrNull(1) }) Screen.Agent(last[1])
            else Screen.Home
    }

    /**
     * The machine menu's "All servers…" (2.2.5, Bill: Back from the list left the app). It used to
     * disconnect, which made the list the app's main screen, so Back closed the app. It now opens
     * the list over the open server, like the drawer's "Servers…": Back returns to this screen.
     */
    fun showAllServers() = openServers()

    /** Back on the server list (2.2.7: always somewhere in the app; true for the callers that ask). */
    fun leaveServers(): Boolean {
        screen = serversBack
        return true
    }

    /**
     * Closes a server's form without saving (Cancel, or Back), back to the server list. A new
     * server's key made in the form goes with it ([newServerId] is that draft's id).
     */
    fun closeServerForm(newServerId: String?) {
        if (newServerId != null) forgetGeneratedKey(newServerId)
        screen = Screen.Servers
    }

    fun saveServer(server: Server) {
        store.save(server)
        reloadServers()
        if (current?.id == server.id) {
            if (current?.paneQuotaCommand != server.paneQuotaCommand) {
                rawWorkPanes = rawWorkPanes.map { it.copy(quotaReading = null) }
                applyWorkStatus()
            }
            current = server
        }
        if (watchOthers && herdr != null) fleet?.watch(watchable())
        screen = Screen.Servers
    }

    fun deleteServer(server: Server) {
        // Its kept chats go with it, from memory and from the phone (1.2.9).
        transcriptCache.keys.filter { it.startsWith("${server.id}|") }.forEach { transcriptCache.remove(it) }
        viewModelScope.launch(Dispatchers.IO) { chatStore?.removeServer(server.id) }
        if (current?.id == server.id) {
            paneReader.refused = paneReader.connection
            paneReader.stop()
        }
        paneReader.screens.dropServer(server.id)
        viewPlaces.dropServer(server.id)
        questionLogs.keys.filter { it.startsWith("${server.id}|") }.forEach { questionLogs.remove(it) }
        boardProbeJobs.remove(server.id)?.cancel()
        boardProbeRetry.remove(server.id)
        boardStore.forget(server.id)
        boardConnections.remove(server.id)
        cardCache.dropServer(server.id)
        dropAnswers(server.id)
        com.billmongan.herdrdroid.diag.ParserGaps.kept.clear()
        store.delete(server.id)
        SshKeyVault.delete(server.keystoreAlias)
        prefs.forgetQuotas(server.id)
        reloadServers()
        screen = Screen.Servers
    }

    fun savedPassword(server: Server): String? =
        server.passwordCipher?.let { c -> runCatching { PasswordVault.decrypt(c) }.onFailure { lockedFor(server, it) }.getOrNull() }

    /** Servers already told "unlock to keep watching" since the last unlock. */
    private val lockedNoticeSent = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /**
     * A saved secret couldn't be read because the fingerprint window passed (1.3.1): in the
     * background, one notification per server says to unlock, instead of watching failing silently.
     */
    private fun lockedFor(server: Server, e: Throwable) {
        if (e !is com.billmongan.herdrdroid.store.VaultLocked) return
        com.billmongan.herdrdroid.diag.DiagLog.log("vault", "${server.label}: saved secret locked (fingerprint window passed)")
        if (!foreground && lockedNoticeSent.add(server.id)) Notify.locked(getApplication(), server.id, server.label)
    }

    /** True when the server can be opened without typing anything: a key in use, or a saved password. */
    fun canSignInSilently(server: Server) = (server.useKey && server.hasKey) || server.passwordCipher != null

    // ---- Keys -------------------------------------------------------------------------------

    private fun keyComment() = "herdrdroid@" + (Build.MODEL ?: "android").replace(' ', '-').lowercase()

    /** Makes a key for this server inside the phone's Keystore and returns its authorized_keys line. */
    fun generateKey(serverId: String): String? {
        val alias = "herdrdroid_ssh_$serverId"
        SshKeyVault.delete(alias)
        return runCatching {
            SshKeyVault.generate(alias)
            SshKeyVault.publicKey(alias)?.let { authorizedKeysLine(it, keyComment()) }
        }.getOrElse {
            error = "Couldn't make a key on this phone: ${it.message}"
            null
        }
    }

    fun publicKeyLine(serverId: String): String? =
        SshKeyVault.publicKey("herdrdroid_ssh_$serverId")?.let { authorizedKeysLine(it, keyComment()) }

    fun forgetGeneratedKey(serverId: String) = SshKeyVault.delete("herdrdroid_ssh_$serverId")

    /** The authorized_keys line for a server's current key, if it has one. */
    fun keyLineFor(server: Server): String? = when (server.keyKind) {
        "keystore" -> publicKeyLine(server.id)
        "imported" -> server.keyCipher?.let { c ->
            runCatching {
                val pass = server.keyPassCipher?.let { PasswordVault.decrypt(it) }
                authorizedKeysLine(readKeyFile(PasswordVault.decrypt(c), pass), "imported")
            }.getOrNull()
        }
        else -> null
    }

    /** Checks an imported key file opens (with its passphrase) and returns its authorized_keys line. */
    fun checkKeyFile(pem: String, passphrase: String?): Result<String> = runCatching {
        authorizedKeysLine(readKeyFile(pem, passphrase), "imported")
    }.recoverCatching { throw IllegalArgumentException("That key couldn't be opened. Check the passphrase. (${it.message})") }

    // ---- Settings ---------------------------------------------------------------------------

    fun setTheme(mode: ThemeMode) {
        themeMode = mode
        prefs.theme = mode.name
    }

    fun chooseReadingFont(f: ReadingFont) {
        readingFont = f
        prefs.readingFont = f.name
    }

    fun setKeysShown(on: Boolean) {
        showKeys = on
        prefs.showKeys = on
    }

    fun setQuotasShown(on: Boolean) {
        showQuotas = on
        prefs.showQuotas = on
        if (on && herdr != null) startQuotaChecks()
        if (!on) quotaJob?.cancel()
    }

    /** Pinch-to-zoom on the agent screen; saved for this server a moment after the pinch ends. */
    fun setTextSize(size: Float) {
        val s = current ?: return
        val v = size.coerceIn(8f, 24f)
        current = s.copy(textSize = v)
        textSizeJob?.cancel()
        textSizeJob = viewModelScope.launch {
            delay(700)
            current?.let { store.save(it); reloadServers() }
        }
    }

    // ---- Connecting -------------------------------------------------------------------------

    private fun credentialsFor(server: Server, password: String?): Credentials {
        val key = if (!server.useKey) null else when (server.keyKind) {
            "keystore" -> KeySource.Keystore(server.keystoreAlias)
            "imported" -> server.keyCipher?.let { c ->
                runCatching {
                    KeySource.Imported(PasswordVault.decrypt(c), server.keyPassCipher?.let { PasswordVault.decrypt(it) })
                }.onFailure { lockedFor(server, it) }.getOrNull()
            }
            else -> null
        }
        return Credentials(key, password)
    }

    fun connect(server: Server, password: String?, remember: Boolean, openAgent: Boolean = false, voice: Boolean = false) {
        if (connecting) {
            val want = pendingOpen
            cancelConnect()
            pendingOpen = want
        }
        pendingHostKey = null
        pendingBackendChoice = null
        needPasswordFor = null
        connecting = true
        error = null
        val run = ++connectRun
        connectJob = viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            var stage = com.billmongan.herdrdroid.diag.LinkDiag.Stage.LOGIN
            val creds = credentialsFor(server, password)
            val s = HerdrSsh(server.host, server.port, server.user, creds, server.fingerprint, SshKeyVault::provider, server.wsUrl?.takeIf { server.overWebSocket }, diagServerId = server.id,
                learnedMss = { net -> learnedMssFor(server.id, net) }).also { it.sessionFallback = { sessionMssFor(server.id) } }
            // 2.2.7: a read with no first byte for a while falls back early (see [onFirstByteStall]).
            s.firstByteStallListener = { viewModelScope.launch(Dispatchers.Main) { onFirstByteStall(s) } }
            connectingSsh = s
            try {
                // Back to the server just left: its connection is kept open for a few minutes, so
                // it is used again at once after one quick check, with no sign-in or detection.
                // Or the watcher's own live connection to it, so switching servers from the drawer
                // is quick too.
                val kept = takeParked(server.id)
                    ?: fleet?.take(server.id)?.let { (fs, fh) -> Parked(server.id, fs, fh, fh.backend, System.currentTimeMillis()) }
                val reused = kept != null && runCatching { kotlinx.coroutines.withTimeout(6_000) { kept.herdr.check() } }.isSuccess
                if (kept != null && !reused) kept.ssh.close()
                if (!isActive || run != connectRun) {
                    if (reused) kept?.ssh?.close()
                    s.close()
                    return@launch
                }
                val sNow: HerdrSsh
                val h: Herdr
                if (reused) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("connect", "reusing the connection kept from a moment ago")
                    s.close()
                    sNow = kept!!.ssh
                    h = kept.herdr
                    activeBackend = kept.backend
                } else {
                    sNow = s
                    // Which herdr: the server's choice, or whichever one is running there.
                    // 2.2.5: the probe's first command opens the connection, so a failure before it
                    // answers is the sign-in's (login); after, the probe's.
                    stage = com.billmongan.herdrdroid.diag.LinkDiag.Stage.PROBE
                    val found = detectBackend(s, server.herdrPath)
                    if (!isActive || run != connectRun) { s.close(); return@launch }
                    com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, com.billmongan.herdrdroid.diag.LinkDiag.Stage.LOGIN, "ok", System.currentTimeMillis() - t0,
                        mapOf("transport" to s.transportName, "algs" to s.negotiated?.let { "[" + it + "]" }))
                    val backend = when (server.backend) {
                        "tui" -> Backend.TUI
                        "core" -> Backend.CORE
                        else -> when {
                            found.tuiRunning && found.coreRunning -> {
                                s.close()
                                pendingBackendChoice = PendingBackend(server, password, remember)
                                return@launch
                            }
                            found.coreRunning -> Backend.CORE
                            found.tuiRunning -> Backend.TUI
                            found.tuiInstalled -> Backend.TUI
                            found.coreInstalled -> Backend.CORE
                            else -> Backend.TUI
                        }
                    }
                    com.billmongan.herdrdroid.diag.DiagLog.log("connect", "herdr on this computer: TUI ${if (found.tuiRunning) "running" else if (found.tuiInstalled) "installed" else "absent"}, " +
                        "herdr-core ${if (found.coreRunning) "running" else if (found.coreInstalled) "installed" else "absent"}; using ${if (backend == Backend.CORE) "herdr-core" else "herdr"}")
                    activeBackend = backend
                    com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, com.billmongan.herdrdroid.diag.LinkDiag.Stage.PROBE, "ok", System.currentTimeMillis() - t0,
                        mapOf("backend" to backend.name.lowercase(), "tui" to (if (found.tuiRunning) "running" else if (found.tuiInstalled) "installed" else "absent"),
                            "core" to (if (found.coreRunning) "running" else if (found.coreInstalled) "installed" else "absent")))
                    stage = com.billmongan.herdrdroid.diag.LinkDiag.Stage.CHANNEL
                    h = Herdr(s, server.herdrPath, backend, found.hcPath)
                    // A WebSocket server may be asleep and take a while to answer, so a failed
                    // connection is tried again with growing waits before it is reported.
                    var wait = 2_000L
                    var tries = 0
                    while (true) {
                        try {
                            h.check()
                            break
                        } catch (e: LinkDown) {
                            if (!isActive || run != connectRun || !server.overWebSocket || ++tries > 4) throw e
                            connectNote = "The server didn't answer yet (it may be waking up). Trying again in ${wait / 1000} s…"
                            delay(wait)
                            wait *= 2
                        }
                    }
                }
                if (!isActive || run != connectRun) { sNow.close(); return@launch }
                connectNote = null
                com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, com.billmongan.herdrdroid.diag.LinkDiag.Stage.CHANNEL, "ok", System.currentTimeMillis() - t0,
                    mapOf("reused" to reused, "transport" to sNow.transportName, "backend" to h.backend.name.lowercase()))
                // 2.2.5: an attempt that a newer one replaced (or Cancel stopped) applies nothing.
                if (run != connectRun) {
                    com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, com.billmongan.herdrdroid.diag.LinkDiag.Stage.APPLY, "stale-attempt-dropped", System.currentTimeMillis() - t0)
                    sNow.close()
                    return@launch
                }
                stage = com.billmongan.herdrdroid.diag.LinkDiag.Stage.APPLY
                var saved = server
                if (remember && password != null) saved = saved.copy(passwordCipher = PasswordVault.encrypt(password))
                if (saved != server) store.save(saved)
                reloadServers()
                closeSession()
                ssh = sNow
                herdr = h
                current = saved
                chatServerId = saved.id
                linkTo(Link.CONNECTED, "signed-in")
                linkProblem = null
                // 2.2.6: a direct TCP session without small packets may fall back to them once.
                beginLinkSession(saved.id)
                // A connection already using small packets does not need the fallback.
                smallPacketFallback.arm(saved.id, !sNow.overWebSocket && sNow.activeMss == null && sNow.lastMssChoice?.mss == null, smallPacketClock(),
                    com.billmongan.herdrdroid.diag.NetworkWatch.changes)
                // What was last seen on this server shows at once; fresh reads replace it.
                panesComplete = false
                panes = serverPanes[saved.id].orEmpty()
                previews = previewCache[saved.id].orEmpty()
                paneDrafts = serverPaneDrafts[saved.id].orEmpty()
                models = modelCache[saved.id].orEmpty()
                efforts = emptyMap()
                contextUse = emptyMap(); lastContextTry = 0L
                quotas = prefs.quotas(saved.id).withNewest(serverQuotas[saved.id].orEmpty(), System.currentTimeMillis())
                lastQuotaTry.clear()
                unlockedThisSession += saved.id
                // Each agent's version on this computer, once per connection (1.4.0), for the parsers.
                agentVersions = emptyMap()
                viewModelScope.launch { quietly { it.agentVersions() }?.let { v -> if (current?.id == saved.id) agentVersions = v } }
                lastStatus.clear()
                // From the drawer or at startup the agent opens directly, with no stop on the tab list.
                if (!openAgent) screen = Screen.Tabs
                transcriptPane = null
                refreshPanes(allowBackground = voice)
                prefetchChats()
                if (showQuotas) startQuotaChecks()
                startWatching()
                pollHermes()
                // Sends held on this server while another was open go on waiting here (2.1.2).
                resumeHeldSends(saved.id)
                // A usage dialog the app left open here (the app was closed or killed) is closed first (2.1.4).
                retryLeftOpenUsage()
                val want = pendingOpen
                pendingOpen = null
                when {
                    want != null && panes.any { it.id == want } -> openPane(want, "after connecting")
                    // From the drawer or at startup: straight to an agent, the one most worth seeing.
                    openAgent -> bestAgent()?.let { openPane(it, "after connecting") } ?: run { screen = Screen.Tabs; drawerOpen = true }
                }
            } catch (e: UnconfirmedHostKey) {
                if (!isActive || run != connectRun) { s.close(); return@launch }
                com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, stage, "failed", System.currentTimeMillis() - t0, mapOf("error" to "UnconfirmedHostKey"))
                s.close()
                pendingHostKey = PendingHostKey(server, password, remember, e.fingerprint)
            } catch (e: HostKeyChanged) {
                if (!isActive || run != connectRun) { s.close(); return@launch }
                com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, stage, "failed", System.currentTimeMillis() - t0, mapOf("error" to "HostKeyChanged"))
                s.close()
                error = hostKeyMessage(e)
            } catch (e: AuthRejected) {
                if (!isActive || run != connectRun) { s.close(); return@launch }
                com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, stage, "failed", System.currentTimeMillis() - t0, mapOf("error" to "AuthRejected"))
                s.close()
                if (server.overWebSocket) {
                    // Key only: there is no password to fall back to.
                    error = authMessage(server, creds, e)
                } else if (password == null && creds.key != null) {
                    error = "The server didn't accept this phone's key. Enter the password to sign in, " +
                        "or add the key to authorized_keys (it's in the server's settings)."
                    needPasswordFor = server
                } else {
                    error = authMessage(server, creds, e)
                }
            } catch (c: CancellationException) {
                // Cancel on the connecting screen: drop the attempt quietly.
                s.close()
                throw c
            } catch (e: Exception) {
                if (!isActive || run != connectRun) { s.close(); return@launch }
                com.billmongan.herdrdroid.diag.LinkDiag.stage(run.toLong(), server.id, stage, "failed", System.currentTimeMillis() - t0,
                    mapOf("error" to com.billmongan.herdrdroid.diag.LinkDiag.errorClass(e), "cause" to e.cause?.let { com.billmongan.herdrdroid.diag.LinkDiag.errorClass(it) }, "exit" to (e as? HerdrError)?.exit))
                s.close()
                error = friendly(e)
            } finally {
                // A cancelled attempt may finish late; it must not touch a newer one.
                if (run == connectRun) {
                    connecting = false
                    connectNote = null
                    connectingSsh = null
                }
            }
        }
    }

    private var connectJob: Job? = null
    private var connectRun = 0
    private var connectingSsh: HerdrSsh? = null

    /**
     * Stops a connection attempt, including its wake-up retries. The screen is freed at once; an
     * attempt still waiting on the network is closed and its result thrown away.
     */
    fun cancelConnect() {
        connectRun++
        connectJob?.cancel()
        connectJob = null
        connectingSsh?.close()
        connectingSsh = null
        connecting = false
        connectNote = null
        pendingOpen = null
    }

    // -- Server status lights ---------------------------------------------------------------------

    enum class Health { NEEDS_YOU, UP, DOWN, LOCKED, CHECKING }

    /** One server's light on the server list, and a short line saying why. */
    data class ServerHealth(val health: Health, val line: String, val at: Long)

    var serverHealth by mutableStateOf<Map<String, ServerHealth>>(emptyMap())
        private set
    private val healthLock = Mutex()

    /**
     * Checks every saved server once (the server list does this about once a minute while it is
     * on screen): a short SSH connection, the agent list, then disconnect. Servers that would
     * need a typed password or a fingerprint first are not contacted.
     */
    suspend fun checkServers() = healthLock.withLock {
        val now = System.currentTimeMillis()
        kotlinx.coroutines.coroutineScope {
            for (server in servers) launch {
                try {
                    checkServer(server, now)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    serverHealth = serverHealth + (server.id to ServerHealth(Health.DOWN, "Could not check this server", now))
                    com.billmongan.herdrdroid.diag.DiagLog.log("check", "server check failed (${e.javaClass.simpleName})")
                }
            }
        }
    }

    private suspend fun checkServer(s: Server, now: Long) {
        // A server that just failed waits out its back-off; its last light stays.
        if (s.id != current?.id && backingOff(s.id)) return
        if (s.fingerprint == null || !canSignInSilently(s)) {
            // It can't be signed in to without asking, but whether it answers at all can be
            // checked: a plain connection with no sign-in. Red when it doesn't answer.
            val answers = reachable(s)
            serverHealth = serverHealth + (s.id to when {
                !answers -> ServerHealth(Health.DOWN, "Can't reach it", now)
                s.fingerprint == null -> ServerHealth(Health.LOCKED, "Reachable · not connected yet", now)
                else -> ServerHealth(Health.LOCKED, "Reachable · sign in to see agents", now)
            })
            return
        }
        serverQuotas = serverQuotas + (s.id to prefs.quotas(s.id))
        // 2.2.8 (Bill: "I'm surprised by how many SSH connections HerdrDroid creates"): a server the
        // watcher already holds a live connection to is checked on that one, not on a new one.
        val watched = if (s.id == current?.id) null else fleet?.herdr(s.id)?.takeIf { it.connectionIdentity != null }
        if (s.id == current?.id && herdr != null && link != Link.CONNECTED) {
            healthFor(s.id)?.let { serverHealth = serverHealth + (s.id to it.copy(at = now)) }
            return
        }
        var freshPeerDrafts: Set<String>? = null
        val panes: List<Pane>? = if (s.id == current?.id && herdr != null) panes
        else if (watched != null) runCatching {
            com.billmongan.herdrdroid.ssh.SshCounts.reused(s.id)
            val listed = watched.panes()
            // 2.2.17: a pane whose status changed loses its Draft flag; the previews below
            // re-peek the eligible panes, so a real draft comes back and an empty box stays cleared.
            val oldStatus = (serverPanes[s.id].orEmpty()).associate { it.id to it.status }
            val newStatus = listed.associate { it.id to it.status }
            // A cold start has no previous status for this server; leave the flags alone and let the
            // preview pass below read the real screens.
            if (oldStatus.isNotEmpty()) {
                serverPaneDrafts = serverPaneDrafts + (
                    s.id to com.billmongan.herdrdroid.herdr.draftsAfterPaneUpdate(serverPaneDrafts[s.id].orEmpty(), oldStatus, newStatus)
                )
            }
            val connection = watched.connectionIdentity
            val sequence = ++modelReadSequence
            val eligible = listed.filter { it.agent != null && (it.scrollOffset ?: 0) == 0 }
            val footers = if (eligible.isEmpty()) emptyMap() else runCatching { watched.previews(eligible.map { it.id }) }.getOrNull()
            if (footers != null && s.id != current?.id && fleet?.herdr(s.id) === watched && watched.connectionIdentity === connection) {
                forgetReplacedModels(s.id, eligible)
                val byId = listed.associateBy { it.id }
                eligible.forEach { p -> footers[p.id]?.let { recordModelFooter(s.id, p, it.tail, sequence) } }
                val detectedDrafts = com.billmongan.herdrdroid.herdr.draftPanes(footers) { byId[it]?.agent }
                freshPeerDrafts = detectedDrafts
                serverPaneDrafts = serverPaneDrafts + (s.id to detectedDrafts)
            } else if (footers == null && s.id != current?.id) {
                val blockedIds = listed.filter { it.status == Status.NEEDS_YOU }.map { it.id }.toSet()
                serverPaneDrafts[s.id]?.minus(blockedIds)?.let { serverPaneDrafts = serverPaneDrafts + (s.id to it) }
            }
            withBusy(listed, runCatching { watched.workCounts(watched.panes0Cache, transcriptScript).second }.getOrDefault(emptyMap()))
        }.getOrNull()
        else runCatching {
            val ssh = HerdrSsh(s.host, s.port, s.user, credentialsFor(s, savedPassword(s)), s.fingerprint, SshKeyVault::provider, s.wsUrl?.takeIf { s.overWebSocket }, diagServerId = s.id,
                learnedMss = { net -> learnedMssFor(s.id, net) }).also { it.sessionFallback = { sessionMssFor(s.id) } }
            try {
                val d = if (s.backend == null) detectBackend(ssh, s.herdrPath) else null
                val core = s.backend == "core" || (d != null && d.coreRunning && !d.tuiRunning)
                val h = Herdr(ssh, s.herdrPath, if (core) Backend.CORE else Backend.TUI, d?.hcPath)
                // Agents whose subagents or background shells still run count as working
                // here too, so the server list says "working" before its cards are opened.
                val list = withBusy(h.panes(), runCatching { h.workCounts(h.panes0Cache, transcriptScript).second }.getOrDefault(emptyMap()))
                // The light goes up now; the usage checks that are due follow in the
                // background on this same connection, then it closes.
                // Usage that is due there is checked on every background round, not only at
                // startup, so every server's cards have current usage ready.
                val due = s.id !in startupQuotasDone
                if (due) viewModelScope.launch {
                    try { runCatching { startupQuotas(s, h, list) } } finally { ssh.close() }
                }
                if (!due) ssh.close()
                list
            } catch (e: Exception) {
                ssh.close()
                throw e
            }
        }.onFailure {
            // 2.2.7: why the light went red (names and numbers only).
            com.billmongan.herdrdroid.diag.DiagLog.log("check", "server=${com.billmongan.herdrdroid.diag.LinkDiag.serverTag(s.id)} result=down " +
                "reason=${com.billmongan.herdrdroid.diag.LinkDiag.errorClass(it)} " +
                "net=${com.billmongan.herdrdroid.diag.NetworkWatch.type} session=${if (s.id == current?.id) link.name.lowercase() else "none"}")
        }.getOrNull()
        panes?.let { serverPanes = serverPanes + (s.id to it) }
        if (watched == null && s.id != current?.id && panes != null) {
            val blockedIds = panes.filter { it.status == Status.NEEDS_YOU }.map { it.id }.toSet()
            serverPaneDrafts[s.id]?.minus(blockedIds)?.let { serverPaneDrafts = serverPaneDrafts + (s.id to it) }
        }
        if (s.id != current?.id) { if (panes == null) failed(s.id) else succeeded(s.id) }
        val confirmedDrafts = when {
            s.id == current?.id -> paneDrafts
            watched != null -> freshPeerDrafts.orEmpty()
            else -> emptySet()
        }
        val effectiveNeedsYou = panes?.filter { it.status == Status.NEEDS_YOU && it.id !in confirmedDrafts }.orEmpty()
        val h = when {
            panes == null -> ServerHealth(Health.DOWN, "Can't reach it", now)
            effectiveNeedsYou.isNotEmpty() ->
                ServerHealth(Health.NEEDS_YOU, "${effectiveNeedsYou.size} need you · ${panes.count { it.status == Status.WORKING }} working", now)
            else -> {
                val w = panes.count { it.status == Status.WORKING }
                ServerHealth(Health.UP, if (w > 0) "Up · $w working" else "Up · agents idle", now)
            }
        }
        serverHealth = serverHealth + (s.id to h)
    }

    // -- The app lock ------------------------------------------------------------------------------

    /** Ask for the fingerprint when the app opens (one setting for the whole app). */
    var appLock by mutableStateOf(prefs.appLock ?: servers.any { it.biometric })
        private set
    /**
     * True until the fingerprint is given, when the lock is on, and (1.3.1) whenever the saved
     * secrets' 4-hour fingerprint window has passed or they still need re-sealing under the new
     * keys. Nothing is contacted while locked.
     */
    var locked by mutableStateOf(appLock || vaultNeedsUnlock())
        private set

    /** The saved passwords, keys and chats can't be read now, or still need their one-time re-seal. */
    private fun vaultNeedsUnlock(): Boolean = runCatching {
        com.billmongan.herdrdroid.store.Vaults.migrationPending(getApplication()) || com.billmongan.herdrdroid.store.Vaults.locked()
    }.getOrDefault(false)

    fun changeAppLock(on: Boolean) {
        appLock = on
        prefs.appLock = on
    }

    fun unlocked() {
        com.billmongan.herdrdroid.store.Vaults.justUnlocked()
        lockedNoticeSent.clear()
        // The first unlock after 1.3.0 re-seals the saved secrets and chats under the new keys.
        if (com.billmongan.herdrdroid.store.Vaults.migrationPending(getApplication())) viewModelScope.launch(Dispatchers.IO) {
            val r = com.billmongan.herdrdroid.store.Vaults.migrate(getApplication(), store, java.io.File(getApplication<Application>().noBackupFilesDir, "chats"))
            com.billmongan.herdrdroid.diag.DiagLog.log("vault", "migration: $r")
            withContext(Dispatchers.Main) { reloadServers() }
        }
        locked = false
        updateAgentMessagingSession()
        startBackgroundChecks()
        autoOpen()
        pendingNotification?.let { (s, p) -> pendingNotification = null; openFromNotification(s, p) }
        resumePendingHermesPrompt()
    }

    private var pendingNotification: Pair<String, String>? = null

    private var backgroundChecks: Job? = null

    /**
     * Every server's agents, read in the background about once a minute while the app is in
     * front, and kept: the server list, the machine menu and each server's cards show them at once.
     */
    fun startBackgroundChecks() {
        if (backgroundChecks?.isActive == true || locked) return
        ensureFleet()
        backgroundChecks = viewModelScope.launch {
            while (isActive) {
                if (foreground) runCatching { checkServers() }
                delay(60_000)
            }
        }
    }

    // -- Every server at startup: agents, models and usage ------------------------------------------

    /** The agents last seen on each server, for the server list. */
    var serverPanes by mutableStateOf<Map<String, List<Pane>>>(emptyMap())
        private set
    /** The usage readings saved for each server, for the server list. */
    var serverQuotas by mutableStateOf<Map<String, Map<String, QuotaReading>>>(emptyMap())
        private set
    private val startupQuotasDone = mutableSetOf<String>()

    /** Collect due CLI reports and footer readings on the background server round. */
    private suspend fun startupQuotas(s: Server, h: Herdr, fresh: List<Pane>) {
        // One check at a time per server; each reading is asked for again only when it is due.
        if (!startupQuotasDone.add(s.id)) return
        try { startupQuotasRun(s, h, fresh) } finally { startupQuotasDone.remove(s.id) }
    }

    private suspend fun startupQuotasRun(s: Server, h: Herdr, fresh: List<Pane>) {
        val stored = prefs.quotas(s.id).toMutableMap()
        val now = System.currentTimeMillis()
        val byAgent = fresh.mapNotNull { p -> QuotaProfiles.key(p.agent)?.let { it to p } }.groupBy({ it.first }, { it.second })
        for ((agentKey, list) in byAgent) {
            val profile = QuotaProfiles.forAgent(list.first().agent) ?: continue
            val every = profile.everyMinutes * 60_000L
            if (maxOf(stored[agentKey]?.at ?: 0L, backgroundTry["${s.id}/$agentKey"] ?: 0L) > now - every) continue
            if (!profile.hasPassiveSource) continue
            // Let the open server collect its own footer readings.
            if (s.id == current?.id && profile.screenUsage != null) continue
            backgroundTry["${s.id}/$agentKey"] = now
            val r = try {
                h.readQuota(list.map { it.id }, profile)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (r != null) {
                if (stored.withNewest(mapOf(agentKey to r), now)[agentKey] != r) continue
                stored[agentKey] = r
                recordQuota(s.id, agentKey, r)
            }
        }
        // The open server's own round may have saved newer readings meanwhile.
        prefs.saveQuotas(s.id, prefs.quotas(s.id).withNewest(stored, now))
        // Models for the drawer, read only (nothing is typed): every agent's from the footer it
        // draws, and Claude's (whose footer has none) from its session log.
        val withAgent = fresh.filter { it.agent != null && (it.scrollOffset ?: 0) == 0 }
        val sequence = ++modelReadSequence
        val footers = runCatching { h.previews(withAgent.map { it.id }) }.getOrNull().orEmpty()
        val fromLogs = runCatching { h.logModels(withAgent.filter { it.id !in footers ||
            footerModel(it.agent, footers.getValue(it.id).tail) == null }) }.getOrNull().orEmpty()
        if (s.id != current?.id) {
            val fallback = fromLogs.filterKeys { id ->
                val p = withAgent.firstOrNull { it.id == id }
                p != null && lastModelFooter[s.id to id]?.first?.sameCardOccupant(p) != true
            }
            if (fallback.isNotEmpty()) {
                modelCache[s.id] = modelCache[s.id].orEmpty() + fallback
                modelsVersion++
            }
            forgetReplacedModels(s.id, withAgent)
            withAgent.forEach { p -> footers[p.id]?.let { recordModelFooter(s.id, p, it.tail, sequence) } }
        }
        serverQuotas = serverQuotas + (s.id to stored.toMap())
        // The open server's cards take the new readings at once.
        if (s.id == current?.id) quotas = quotas.withNewest(stored, now)
    }

    /**
     * Whether a server answers, without signing in: a TCP connection to its SSH port, or for a
     * WebSocket server the upgrade (closed at once). Ten seconds at most.
     */
    /** Servers that failed recently, and when to try them again (1, 2, 4… up to 10 minutes). */
    private val backoff = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()

    private fun backingOff(id: String) = (backoff[id]?.first ?: 0L) > System.currentTimeMillis()
    private fun failed(id: String) {
        val step = (backoff[id]?.second ?: 30_000L) * 2
        val wait = step.coerceAtMost(10 * 60_000L)
        backoff[id] = (System.currentTimeMillis() + wait) to wait
        com.billmongan.herdrdroid.diag.DiagLog.log("check", "server ${servers.firstOrNull { it.id == id }?.label} unreachable; next try in ${wait / 1000} s")
    }
    private fun succeeded(id: String) { backoff.remove(id) }

    private suspend fun reachable(s: Server): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (s.overWebSocket) {
                com.billmongan.herdrdroid.ssh.WsBridge.open(s.wsUrl!!, timeoutMs = 10_000).close("reachability check")
            } else {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress(s.host, s.port), 10_000) }
            }
            true
        }.getOrDefault(false)
    }

    /** Both herdr and herdr-core run on a server set to Automatic: the user picks one. */
    data class PendingBackend(val server: Server, val password: String?, val remember: Boolean)

    var pendingBackendChoice by mutableStateOf<PendingBackend?>(null)
        private set
    /** Which herdr the open server is driven through. */
    var activeBackend by mutableStateOf(Backend.TUI)
        private set

    /** Saves the choice for that server and connects with it. */
    fun chooseBackend(core: Boolean) {
        val p = pendingBackendChoice ?: return
        pendingBackendChoice = null
        val saved = p.server.copy(backend = if (core) "core" else "tui")
        store.save(saved)
        reloadServers()
        connect(saved, p.password, p.remember)
    }

    /**
     * Both: the server stays as the herdr (TUI) entry, and a second entry for the same computer
     * shows its Herdr App (herdr-core) agents. Each keeps its own agents; the drawer lists both.
     */
    fun chooseBothBackends() {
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

    fun dismissBackendChoice() { pendingBackendChoice = null }

    /** Shown while a sleeping server is being retried. */
    var connectNote by mutableStateOf<String?>(null)
        private set

    fun acceptHostKey() {
        val p = pendingHostKey ?: return
        pendingHostKey = null
        val pinned = p.server.copy(fingerprint = p.fingerprint)
        store.save(pinned)
        reloadServers()
        connect(pinned, p.password, p.remember)
    }

    fun rejectHostKey() {
        pendingHostKey = null
    }

    /** A connection kept open after leaving a server, so going back to it is quick. */
    private class Parked(val serverId: String, val ssh: HerdrSsh, val herdr: Herdr, val backend: Backend, val at: Long)
    private var parked: Parked? = null
    private var parkJob: Job? = null
    private val PARK_MILLIS = 5 * 60_000L

    /** Transfers the parked connection to a reconnect, or closes it before another server starts. */
    private fun takeParked(serverId: String): Parked? {
        val previous = parked
        parked = null
        parkJob?.cancel()
        return previous?.takeIf {
            it.serverId == serverId && System.currentTimeMillis() - it.at < PARK_MILLIS
        }.also { kept -> if (kept == null) previous?.ssh?.close() }
    }

    /** Keeps the open server's connection for [PARK_MILLIS], then closes it if unused. */
    private fun park() {
        val s = ssh ?: return
        val h = herdr ?: return
        val id = current?.id ?: return
        parked?.ssh?.close()
        parked = Parked(id, s, h, activeBackend, System.currentTimeMillis())
        ssh = null
        herdr = null
        parkJob?.cancel()
        parkJob = viewModelScope.launch {
            delay(PARK_MILLIS)
            parked?.let { if (it.serverId == id) { it.ssh.close(); parked = null } }
        }
    }

    private fun closeSession() {
        carriedAnswer = null
        smallPacketFallback.disarm()
        clearPanePrefetch()
        // The open chat is kept before the connection goes, so a reconnect shows it at once (1.2.9).
        stashOpenChat()
        hermesPoll?.cancel()
        stopHermesGatewayObserver()
        hermesGatewayAnswerAttempt = null
        hermesGatewayAnswering = null
        hermesLiveStates = emptyList()
        stopHermesPromptWatch()
        hermesFeedPrompts = emptyList()
        hermesFeedRetryAt = 0L
        hermesFeedFailures = 0
        hermesPromptCards = emptyList()
        hermesPromptActivity = emptyList()
        pendingHermesOpen = null
        clearHermesPromptNotifications()
        rawWorkPanes = emptyList()
        workCounts = emptyMap()
        busyCounts = emptyMap()
        work = emptyMap()
        endedProcs = emptyMap()
        workScreens = emptyMap()
        movedToBackground = emptyMap()
        openUsage = null
        hermes?.close()
        hermes = null
        reconnectJob?.cancel()
        quotaJob?.cancel()
        queue.clear()
        pendingSends = pendingSends.filterNot { it.awaitingLink }
        queuedCount = 0
        ssh?.close()
        ssh = null
        herdr = null
    }

    /**
     * Leaves the open server without going back to the server list (switching to an agent on
     * another server): its connection is parked for a quick return and the watcher takes it over.
     */
    private fun disconnectQuietly() {
        watchJob?.cancel()
        park()
        closeSession()
        current = null
        panesComplete = false
        panes = emptyList()
        quotas = emptyMap()
        contextUse = emptyMap(); lastContextTry = 0L
        linkTo(Link.CONNECTED, "left-quietly")
        linkProblem = null
    }

    /** [byUser]: an answer that waits for this server goes with it; after a problem it stays and says what became of it. */
    fun disconnect(byUser: Boolean = true) {
        current?.id?.let { cardCache.dropServer(it); if (byUser) dropAnswers(it) }
        endLinkSession("disconnect")
        smallPacketFallback.disarm()
        fleet?.stop()
        fleet = null
        watchJob?.cancel()
        WatchService.stop(getApplication())
        ssh?.clearSmallPackets()
        park()
        closeSession()
        current?.id?.let { sessionSmallPackets.remove(it) }
        current = null
        panesComplete = false
        panes = emptyList()
        quotas = emptyMap()
        contextUse = emptyMap(); lastContextTry = 0L
        linkTo(Link.CONNECTED, "disconnected")
        linkProblem = null
        screen = Screen.Servers
    }

    // ---- Staying connected ------------------------------------------------------------------

    // The existing polling flag defaults to foreground for legacy behavior. Messaging instead
    // waits for the first real foreground event and never runs under background Watching.
    internal var agentMessagingForeground by mutableStateOf(false)
    private var agentMessagingActivation: Job? = null
    private var agentMessagingRunning: Job? = null

    private fun updateAgentMessagingSession() {
        updateNoticeLoop()
        if (!agentMessagingEnabled || !agentMessagingForeground || locked) {
            clearCrossServerCards()
            agentMessagingActivation?.cancel()
            agentMessagingActivation = null
            return
        }
        val runSession = runAgentMessagingSession ?: return
        if (agentMessagingActivation != null) return // No automatic restart within this activation.
        val previous = agentMessagingRunning
        val next = viewModelScope.launch(start = CoroutineStart.LAZY) {
            // A canceled activation that never started must not hide older in-flight cleanup.
            previous?.join()
            agentMessagingRunning = coroutineContext[Job]
            runSession(this)
        }
        agentMessagingActivation = next
        next.start()
    }

    /** The app is visible again. After more than a few seconds away the old socket is likely dead,
     *  so it is replaced before any poll can stall on it. */
    fun onForeground(handsFreeActive: Boolean = false) {
        foreground = true
        tuneFleet()
        // Only an already-running, explicitly started session can defer the app prompt.
        // Keystore authentication and any lock already in effect are unchanged.
        if (!handsFreeActive) refreshAppLock()
        if (backgroundAt > 0 && !locked) refreshWaitingSummaryAndTile()
        if (backgroundAt > 0) refreshQuotasOnReturn()
        if (watchOthers && herdr != null) fleet?.watch(watchable())
        if (herdr != null && backgroundAt > 0) {
            if (current?.overWebSocket == true) {
                if (link != Link.CONNECTED) startReconnect()
            } else if (System.currentTimeMillis() - backgroundAt > 8_000) {
                ssh?.reset()
                linkLost(null, "resume")
            }
        }
        backgroundAt = 0L
        agentMessagingForeground = true
        updateAgentMessagingSession()
        alertHermesPrompts()
        resumePendingHermesPrompt()
    }

    internal fun onHandsFreeEnded() {
        // A confirmed message still waiting for the SSH lock must not go out after hands-free ends.
        writeGate.revokeAll()
        if (foreground) refreshAppLock()
    }

    internal fun refreshAppLock(needsUnlock: Boolean = vaultNeedsUnlock()) {
        if (!locked && needsUnlock) {
            writeGate.revokeAll()
            locked = true
            summaryOrigins.clear()
            cardCache.clear()
            com.billmongan.herdrdroid.diag.ParserGaps.kept.clear()
            stopHermesGatewayObserver()
            stopHermesPromptWatch()
            updateAgentMessagingSession()
            clearPanePrefetch()
            paneReader.screens.clear()
            viewPlaces.clear()
            refreshWaitingSummaryAndTile()
        }
    }

    fun onBackground() {
        agentMessagingForeground = false
        updateAgentMessagingSession()
        foreground = false
        // The vault can lock while the app is away (release audit L3): engage the app lock here too,
        // so the waiting summary is reposted with its public body instead of keeping the private one.
        refreshAppLock()
        if (!locked) refreshWaitingSummaryAndTile()
        stopHermesGatewayObserver()
        tuneFleet()
        clearPanePrefetch()
        backgroundAt = System.currentTimeMillis()
        // The open chat is written to the phone, so reopening the app shows it at once (1.2.9).
        val open = transcriptPane
        val sid = current?.id
        if (open != null && sid != null && transcriptState == TranscriptMode.ON && transcriptCursor.isNotEmpty() &&
            !hermesResumeWait.containsKey(ck(open)) && !hermesRebindHold.containsKey(ck(open))
        ) persistChat(sid, open, openChatNow(open))
        // Other servers reached over a WebSocket are let go too (watchable() now leaves them out).
        fleet?.watch(watchable())
        // Close a WebSocket connection right away: holding it open would keep that server awake.
        if (current?.overWebSocket == true) {
            stopHermesPromptWatch()
            hermes?.close()
            hermes = null
            hermesFeedPrompts = emptyList()
            hermesPromptCards = emptyList()
            clearHermesPromptNotifications()
            ssh?.reset()
            linkLost(null, "background")
        } else {
            if (!watching) stopHermesPromptWatch()
            // With a pane on screen, [watchShownPane] does this once it is really gone: a rotation only passes through here.
            if (screen !is Screen.Agent) alertHermesPrompts()
        }
    }

    internal fun linkLostForPaneRead(e: Exception?, reason: String? = null) = linkLost(e, reason)

    private fun linkLost(e: Exception?, reason: String? = null) {
        if (herdr == null) return
        // 2.2.6: soon after sign-in, a drop may be large replies lost on the Wi-Fi; the reconnect
        // below then uses small packets (once per sign-in). Every caller has checked that the
        // failure is the open connection's.
        // 2.2.7 (Grok's review of 8fab7a9): only a real failure counts. Every call with no error
        // is a reconnect the app chose (coming back from the background, a send queued while the
        // link still looked up) and names its reason; silent keepalives arrive as a LinkDown.
        val fellBack = reason == null && e != null && maybeSmallPacketFallback(e, ssh)
        if (link == Link.CONNECTED) {
            // 2.2.6: the error's class chain, the silence before it and the keepalive setting.
            val sh = ssh
            val last = sh?.inbound?.lastAt?.takeIf { it > 0L }
            com.billmongan.herdrdroid.diag.DiagLog.log("link", com.billmongan.herdrdroid.diag.LinkStats.lostLine(
                current?.id, e, last?.let { System.currentTimeMillis() - it }, com.billmongan.herdrdroid.ssh.KEEPALIVE_SECONDS, sh?.inbound?.bytes ?: 0L,
            ))
            reconnectReason = reason ?: if (fellBack) "small-packets-fallback" else if (e == null) "read-timeout" else "link-lost"
            clearCrossServerCards()
            clearPanePrefetch()
            linkProblem = null
            linkTo(Link.RECONNECTING, "link-lost:${com.billmongan.herdrdroid.diag.LinkDiag.errorClass(e)}")
            downSince = System.currentTimeMillis()
        }
        startReconnect()
    }

    private fun startReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = viewModelScope.launch {
            var wait = 1_000L
            var attempt = 0
            var backoff = 0L
            while (isActive) {
                val h = herdr ?: return@launch
                // Behind, only while Watching (1.4.0, from a code review: alerts for the open server
                // stopped until the app was opened again), and never for a WebSocket server, which
                // isn't held open in the background; then no faster than every 15 s (60 s, screen off).
                if (!foreground) {
                    if (!watching || current?.overWebSocket == true) { delay(1_000); continue }
                    wait = if (screenOn()) 15_000L else 60_000L
                }
                val tryAt = System.currentTimeMillis()
                attempt++
                linkSession?.let { it.reconnectAttempts++ }
                try {
                    ssh?.reset()
                    h.check()
                    if (!isActive || herdr !== h || !foreground && current?.overWebSocket == true) return@launch
                    linkSession?.let { it.reconnectSuccesses++ }
                    com.billmongan.herdrdroid.diag.DiagLog.log("link", com.billmongan.herdrdroid.diag.LinkStats.reconnectLine(
                        current?.id, attempt, backoff, reconnectReason, "ok", System.currentTimeMillis() - tryAt))
                    linkTo(Link.CONNECTED, "reconnected")
                    questionsFeed.poke()
                    // 2.2.7: signed in again after a network change: the fallback watches this connection.
                    rearmAfterSignIn()
                    linkProblem = null
                    flushQueue()
                    refreshPanes()
                    return@launch
                } catch (c: CancellationException) {
                    throw c
                } catch (e: AuthRejected) {
                    if (!isActive || herdr !== h || !foreground && current?.overWebSocket == true) return@launch
                    stopForProblem(authMessage(current, null, e))
                    return@launch
                } catch (e: HostKeyChanged) {
                    if (!isActive || herdr !== h || !foreground && current?.overWebSocket == true) return@launch
                    stopForProblem(hostKeyMessage(e))
                    return@launch
                } catch (e: Exception) {
                    if (!isActive || herdr !== h || !foreground && current?.overWebSocket == true) return@launch
                    // Each failed try once, then (a long outage) every tenth.
                    if (attempt <= 5 || attempt % 10 == 0) com.billmongan.herdrdroid.diag.DiagLog.log("link", com.billmongan.herdrdroid.diag.LinkStats.reconnectLine(
                        current?.id, attempt, backoff, reconnectReason, "failed", System.currentTimeMillis() - tryAt, e))
                    linkProblem = friendly(e)
                    if (System.currentTimeMillis() - downSince > 15_000) linkTo(Link.OFFLINE, "down-over-15s:${com.billmongan.herdrdroid.diag.LinkDiag.errorClass(e)}")
                }
                // A second at a time, so coming back to the front ends a long background wait at once
                // (1.4.1, from a code review: the 15 or 60 s gap went on after the app was opened).
                // Checked each second (1.4.1, from a second review: also when the app came to the
                // front during the attempt itself, before the wait began).
                var waited = 0L
                var cutShort = false
                while (waited < wait) {
                    if (foreground && wait > 8_000) { cutShort = true; break }
                    delay(1_000); waited += 1_000
                }
                backoff = waited
                // 2.2.17: the waits are named in ui.ReconnectBackoff so the banner and this loop agree.
                wait = com.billmongan.herdrdroid.ui.ReconnectBackoff.nextWaitMs(wait, cutShort)
            }
        }
    }

    /** The Retry button on the offline banner. */
    fun retryNow() {
        reconnectReason = "retry-pressed"
        clearPanePrefetch()
        reconnectJob?.cancel()
        linkProblem = null
        linkTo(Link.RECONNECTING, "retry-pressed")
        downSince = System.currentTimeMillis()
        startReconnect()
    }

    private fun stopForProblem(message: String) {
        val server = current
        disconnect(byUser = false)
        error = message
        if (server != null) reloadServers()
    }

    /** Runs a background read. A dropped link turns into a quiet reconnect; nothing is shown. */
    /** The last quiet failure logged, per stage and error class, to keep a polling failure to one line a minute (2.2.5). */
    private val quietFailLogged = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal suspend fun <T> quietly(allowBackground: Boolean = false, block: suspend (Herdr) -> T): T? =
        quietly(allowBackground, null, block)

    private suspend fun <T> quietly(allowBackground: Boolean, stage: com.billmongan.herdrdroid.diag.LinkDiag.Stage?, block: suspend (Herdr) -> T): T? {
        if (!canPoll && !(allowBackground && !locked && link == Link.CONNECTED)) return null
        val h = herdr ?: return null
        return try {
            block(h)
        } catch (c: CancellationException) {
            throw c
        } catch (e: LinkDown) {
            // 2.2.6 (pre-review H1): a read on a connection that is no longer the open one (a
            // server switch closed it) does not reconnect the new one.
            if (herdr === h) linkLost(e)
            null
        } catch (e: AuthRejected) {
            if (herdr === h) stopForProblem(authMessage(current, null, e))
            null
        } catch (e: HostKeyChanged) {
            if (herdr === h) stopForProblem(hostKeyMessage(e))
            null
        } catch (e: Exception) {
            // 2.2.6: a read that timed out soon after sign-in: reconnect once with small packets.
            if (herdr === h && maybeSmallPacketFallback(e, h.transport)) {
                reconnectForFallback(h)
                return null
            }
            // 2.2.5: this used to vanish without a word, so a list that never arrived left no trace.
            if (stage != null) {
                val key = "${stage.label}|${e.javaClass.simpleName}"
                val now = System.currentTimeMillis()
                if (now - (quietFailLogged[key] ?: 0L) >= 60_000L) {
                    quietFailLogged[key] = now
                    com.billmongan.herdrdroid.diag.LinkDiag.stage(connectRun.toLong(), current?.id, stage, "failed",
                        fields = mapOf("error" to com.billmongan.herdrdroid.diag.LinkDiag.errorClass(e), "exit" to (e as? HerdrError)?.exit))
                }
            }
            null
        }
    }

    internal val paneDispatch = com.billmongan.herdrdroid.herdr.PaneDispatch()

    /** Open prompt-write permits and panes being closed (2.0.1 findings 2 and 4). */
    private val writeGate = com.billmongan.herdrdroid.herdr.WriteGate()
    internal val localPromptSend = LocalPromptSend(paneDispatch, writeGate)
    private val paneClose = PaneClose(paneDispatch, writeGate)

    /** One-shot temporary-pane opening and pinned probe state (S3). */
    private val tmpOpener = TmpOpener()
    internal val tmpOfferRegistry = com.billmongan.herdrdroid.herdr.TmpOfferRegistry(com.billmongan.herdrdroid.store.TmpOpenedStore(app))
    private val tmpSendFlow = buildTmpSendFlow(
        { current?.id }, ::clientFor, tmpOpener, ::tmpScriptBytes, ::sendBoundOnce,
        ::composerDraft, ::clearComposerDraft, tmpOfferRegistry,
    )
    internal var tmpOpenState: TmpOpenState by mutableStateOf(TmpOpenState.Idle)
        private set
    private var tmpOpenTaggedServerId by mutableStateOf("")
    private val tmpProbeStore = TmpProbeStore()
    private var tmpProbeServerId by mutableStateOf("")
    internal var tmpProbeResult: TmpProbeResult? by mutableStateOf<TmpProbeResult?>(null)
        private set

    init {
        tmpOpener.listener = { sid, _, st ->
            tmpOpenTaggedServerId = sid
            tmpOpenState = st
        }
    }

    /** The open state tagged to [serverId]'s operation, or Idle for any other server. */
    internal fun tmpOpenStateFor(serverId: String): TmpOpenState =
        if (tmpOpenTaggedServerId == serverId) tmpOpenState else TmpOpenState.Idle

    /**
     * Runs something the user tapped. While the link is down it waits in a queue and goes out once
     * the link is back; only a real refusal from herdr is shown.
     */
    private fun act(paneId: String?, label: String, pendingId: Long? = null, input: Boolean = false,
        ephemeral: Boolean = false, dropped: (() -> Unit)? = null,
        run: suspend (Herdr) -> Unit): Job? {
        val server = current?.id
        // 2.1.1 (Grok's RC review, M1): with no server open (switching to another computer's agent)
        // a pane id names no pane, and the next client to connect may have another pane with that
        // id, so the tap is dropped here, never kept for whichever server comes next.
        if (paneId != null && server == null) {
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "dropped, no computer open: $label")
            pendingId?.let { id -> pendingSends = pendingSends.filterNot { it.id == id } }
            error = "$label: no computer is open, so nothing was sent."
            if (ephemeral) dropped?.invoke()
            return null
        }
        val key = if (paneId != null && (pendingId != null || input)) server!! to paneId else null
        return viewModelScope.launch {
            if (link != Link.CONNECTED || herdr == null) {
                // An ephemeral send (a model-pick step) is never replayed after a reconnect.
                if (ephemeral) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "dropped, the link is down, not replayed: $label")
                    error = "$label: the link is down, so it was not sent and will not be replayed."
                    dropped?.invoke()
                } else enqueue(Queued(paneId, label, pendingId, key, run, server))
                return@launch
            }
            perform(Queued(paneId, label, pendingId, key, run, server, ephemeral, dropped))
        }
    }

    /** An ephemeral send (a model-pick step) is dropped when it cannot go now, never queued for a replay. */
    private fun dropEphemeralOrEnqueue(q: Queued) {
        if (!q.ephemeral) { enqueue(q); return }
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "dropped, not replayed: ${q.label}")
        error = "${q.label}: it could not be sent now, so it was dropped and will not be replayed."
        q.dropped?.invoke()
    }

    private suspend fun perform(q: Queued) {
        val h = herdr ?: run { if (q.ephemeral) q.dropped?.invoke(); return }
        // A pane tap belongs to the server it was made on (2.1.1, Grok's RC review M1), queued or not.
        if (q.paneId != null && q.serverId != current?.id) {
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "dropped, the computer changed: ${q.label}")
            q.pendingId?.let { id ->
                pendingSends = pendingSends.map {
                    if (it.id == id) it.copy(awaitingLink = false, waiting = false, undelivered = true, held = "the computer changed before it went") else it
                }
            }
            // 2.2.19: nor is a text with no row of its own lost (a long reply whose file waited for the link).
            if (q.ephemeral || q.pendingId == null) q.dropped?.invoke()
            return
        }
        // 2.2.6 (Grok's review): notes whether any command of this action reached the computer.
        val trace = com.billmongan.herdrdroid.ssh.SendTrace()
        // The whole action counts as a send in flight, from its guard reads through its write, so
        // the fallback's reconnect can't reset the connection in between (Grok's re-review).
        // 2.2.19: a replay's own job ended long ago, so its row is claimed again here, before it reads or waits for anything.
        val claimed = q.pendingId?.takeIf { id -> pendingSends.any { it.id == id && it.recipient?.agent.equals("claude", true) } }
        val lane = h.transport
        var executing: Herdr? = null
        suspend fun runOn(client: Herdr) {
            // A send waiting for its pane can run on the next connection to the same server.
            executing = client
            q.run(client)
        }
        fun authenticationFailed(message: () -> String) {
            if (herdr === executing) {
                stopForProblem(message())
            } else q.pendingId?.let { id ->
                pendingSends = pendingSends.map {
                    if (it.id == id) it.copy(awaitingLink = false, waiting = false, undelivered = true,
                        held = if (trace.started) MAY_HAVE_SENT else "the send failed on its previous connection") else it
                }
            }
        }
        lane.beginSend()
        try { if (claimed != null) writing = writing + claimed
        kotlinx.coroutines.withContext(trace) {
            val key = q.dispatchKey
            if (key == null) runOn(h)
            else {
                val epoch = writeGate.epoch(key)
                paneDispatch.run(key) {
                    // A close confirmed while this tap waited for the lane drops it, even once the close is over.
                    if (current?.id != key.first || writeGate.isClosing(key) || writeGate.epoch(key) != epoch) {
                        if (q.ephemeral) q.dropped?.invoke()
                        return@run
                    }
                    val connected = herdr
                    if (connected != null && link == Link.CONNECTED) runOn(connected) else dropEphemeralOrEnqueue(q)
                }
            }
        } } catch (c: CancellationException) {
            throw c
        } catch (e: LinkDown) {
            if (trace.started) {
                // It may have reached the computer (the link went, or a reset cut it, mid-command):
                // sending it again could type it twice, so it is reported instead of queued.
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "not sent again, it had started when the link went: ${q.label}")
                q.pendingId?.let { id ->
                    pendingSends = pendingSends.map {
                        if (it.id == id) it.copy(awaitingLink = false, waiting = false, undelivered = true, held = "the link dropped while it was being sent") else it
                    }
                }
                error = "${q.label}: the link dropped while it was being sent. Check the agent before sending it again."
            } else dropEphemeralOrEnqueue(q)
            if (herdr === h) linkLost(e)
        } catch (e: AuthRejected) {
            authenticationFailed { authMessage(current, null, e) }
        } catch (e: HostKeyChanged) {
            authenticationFailed { hostKeyMessage(e) }
        } catch (e: HerdrError) {
            error = "${q.label}: ${e.message}"
        } catch (e: DeliveryUncertain) {
            // 2.2.8 (Codex's re-review 3): a bound write failed after it began: kept as maybe sent, never resent by itself.
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "a write failed after it began; it may have gone in: ${q.label}")
            q.pendingId?.let { id ->
                pendingSends = pendingSends.map {
                    if (it.id == id) it.copy(awaitingLink = false, waiting = false, undelivered = true, held = MAY_HAVE_SENT) else it
                }
                // 2.2.15: a paste whose Enter may not have gone: proven by a read, then Enter once (never retyped).
                pendingSends.firstOrNull { it.id == id }?.let { p -> watchLostEnter(p.serverId, pane(p.paneId), p.id, p.text, herdr) }
            }
            error = "${q.label}: it may have reached the agent (${e.message}). Check the agent before sending it again."
        } catch (e: Exception) {
            error = "${q.label}: ${friendly(e)}"
        } finally {
            lane.endSend()
            if (claimed != null) writing = writing - claimed
        }
    }

    private fun enqueue(q: Queued) {
        q.pendingId?.let { id ->
            if (pendingSends.none { it.id == id }) return
            pendingSends = pendingSends.map { if (it.id == id) it.copy(awaitingLink = true) else it }
        }
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "queued until the link is back: ${q.label}")
        queue.addLast(q)
        queuedCount = queue.size
        if (herdr != null && link == Link.CONNECTED) linkLost(null, "queued-send")
    }

    internal suspend fun flushQueue() {
        while (queue.isNotEmpty() && link == Link.CONNECTED) {
            val q = queue.removeFirst()
            queuedCount = queue.size
            perform(q)
        }
    }

    // ---- Panes ------------------------------------------------------------------------------

    /** When each pane last reported an agent, keyed "server|pane". */
    private val agentSeenAt = mutableMapOf<String, Long>()
    /** 2.2.17: agents that quit out of a pane, their banner note and their one-tap resume. */
    private val agentExits = AgentExitBanner(
        scope = viewModelScope,
        foreground = { foreground },
        acquire = { paneDispatch.tryAcquire(it) },
        closing = { writeGate.isClosing(it) },
        send = { p, exit, terminal, kind, executable, args, connection, allowed ->
            herdr?.submitResumeLaunch(p, exit.agent, terminal, kind, executable, args, connection, allowed)
                ?: Herdr.UpdateRestart.NotSent
        },
        read = { readPane(it) },
    )

    private var paneInventorySequence = 0L
    private var appliedPaneInventorySequence = 0L

    /** 2.2.20: the newest pane list, by its number and when its read began (the send queue waits for a new one). */
    private data class PaneListRead(val sequence: Long, val begun: Long)
    private val paneListRead = kotlinx.coroutines.flow.MutableStateFlow(PaneListRead(0L, 0L))

    private fun publishForegroundInventory(seenServer: String?, fresh0: List<Pane>, complete: Boolean): List<Pane> {
        val before = panes.associateBy { it.id }
        val t = System.currentTimeMillis()
        fresh0.forEach { p ->
            if (p.agent != null) agentSeenAt["$seenServer|${p.id}"] = t
            agentExits.remember("$seenServer|${p.id}", p)
        }
        // Only a complete inventory may prune exited-pane state; a partial poll must not wipe it.
        if (complete && seenServer != null) {
            agentExits.prune(seenServer, fresh0.map { "$seenServer|${it.id}" }.toSet(), complete = true)
        }
        val fresh = fresh0.map { p ->
            val was = before[p.id]?.agent
            if (p.agent == null && was != null && t - (agentSeenAt["$seenServer|${p.id}"] ?: 0L) < 60_000) {
                com.billmongan.herdrdroid.diag.DiagLog.log("pane", "${p.id}: herdr reported no agent; keeping $was")
                p.copy(agent = was)
            } else p
        }
        val previous = rawWorkPanes.associateBy { it.id }
        val unchanged = fresh.filter { p -> previous[p.id]?.sameWorkIdentity(p) == true }.map { it.id }.toSet()
        busyCounts = busyCounts.filterKeys { it in unchanged }
        workCounts = workCounts.filterKeys { it in unchanged }
        work = work.filterKeys { it in unchanged }
        endedProcs = endedProcs.filterKeys { it in unchanged }
        workScreens = workScreens.filterKeys { it in unchanged }
        movedToBackground = movedToBackground.filterKeys { it in unchanged }
        panesComplete = complete
        rawWorkPanes = fresh
        maintainChats(before, fresh)
        // A partial poll (the parser dropped a pane) must not forget stamps for panes it
        // did not read, the same completeness the notice path uses.
        applyWorkStatus(complete = complete)
        return fresh
    }

    suspend fun refreshPanes(allowBackground: Boolean = false) {
        val sequence = ++paneInventorySequence
        val client = herdr
        val readConnection = client?.connectionIdentity
        val prefetchConnection = readConnection?.takeIf { foreground && !locked }
        val readAt = System.currentTimeMillis()
        val begun = android.os.SystemClock.elapsedRealtime()
        val readServer = current?.id
        val quotaCommand = current?.paneQuotaCommand
        quietly(allowBackground, com.billmongan.herdrdroid.diag.LinkDiag.Stage.LIST_READ) { it.paneSnapshot(quotaCommand) }?.let { snapshot ->
            val fresh0 = if (quotaCommand == current?.paneQuotaCommand && client?.connectionIdentity === readConnection)
                snapshot.panes else snapshot.panes.map { it.copy(quotaReading = null, quotaHold = null) }
            // A list read on a connection that has since been replaced (a reconnect, another server)
            // is dropped: it must not land on whichever server is open now.
            if (herdr !== client || current?.id != readServer || sequence < appliedPaneInventorySequence) {
                com.billmongan.herdrdroid.diag.LinkDiag.stage(connectRun.toLong(), readServer, com.billmongan.herdrdroid.diag.LinkDiag.Stage.APPLY, "stale-dropped",
                    System.currentTimeMillis() - readAt, mapOf("parsed" to fresh0.size))
                return
            }
            appliedPaneInventorySequence = sequence
            val before = panes.associateBy { it.id }
            val seenServer = current?.id
            val complete = snapshot.complete && readConnection != null && client?.connectionIdentity === readConnection
            val fresh = publishForegroundInventory(seenServer, fresh0, complete)
            if (complete && seenServer != null) coordinatorSync.refresh(seenServer)
            paneListRead.value = PaneListRead(sequence, begun)
            // 2.2.17: a pane whose status changed loses its Draft flag (a working pane has no
            // unsent draft, and a stale flag from before a submit would show again on return).
            val oldStatus = before.mapValues { it.value.status }
            val newStatus = fresh.associate { it.id to it.status }
            val prevDrafts = paneDrafts
            paneDrafts = com.billmongan.herdrdroid.herdr.draftsAfterPaneUpdate(prevDrafts, oldStatus, newStatus)
            if (seenServer != null) serverPaneDrafts = serverPaneDrafts + (seenServer to paneDrafts)
            // Re-peek every pane that just lost its flag, whatever its new status: the preview reads
            // the real screen, so a genuine draft comes back at once (and stays hidden while working)
            // and an empty box stays cleared.
            val dropped = prevDrafts - paneDrafts
            val repeek = fresh.filter {
                it.id in dropped && it.agent != null && (it.scrollOffset ?: 0) == 0
            }
            if (repeek.isNotEmpty() && client != null && readConnection != null && seenServer != null) {
                val h = client
                val conn = readConnection
                val sid = seenServer
                viewModelScope.launch {
                    val peeks = runCatching { h.previews(repeek.map { it.id }) }.getOrNull() ?: return@launch
                    if (herdr !== h || current?.id != sid || h.connectionIdentity !== conn) return@launch
                    val byId = fresh.associateBy { it.id }
                    val detected = com.billmongan.herdrdroid.herdr.draftPanes(peeks) { byId[it]?.agent }
                    val next = (paneDrafts - repeek.map { it.id }.toSet()) + detected
                    if (next != paneDrafts) {
                        paneDrafts = next
                        serverPaneDrafts = serverPaneDrafts + (sid to next)
                    }
                }
            }
            logListCounts(client, readServer, fresh0.size, System.currentTimeMillis() - readAt)
            current?.let { s -> noticeChanges(s.id, s.label, fresh, complete = complete) { clientFor(s.id) } }
            readServer?.let { discoverBoard(it) }
            if (!ensurePaneReader(prefetchConnection)) schedulePanePrefetch(prefetchConnection)
            // Footers (each agent's model) every 30 seconds wherever you are in the app; before
            // 1.1.5 only the tab list read them, which the agent-first app rarely shows.
            // What runs under each agent (subagents, background tasks, commands it started) every
            // 6 seconds wherever you are, so an agent whose shell is still busy shows as working.
            if (System.currentTimeMillis() - lastWorkAt > 6_000L) {
                lastWorkAt = System.currentTimeMillis()
                viewModelScope.launch { runCatching { refreshWorkCounts() } }
            }
            if (System.currentTimeMillis() - lastPreviewsAt > 30_000L) {
                lastPreviewsAt = System.currentTimeMillis()
                viewModelScope.launch { runCatching { refreshPreviews() } }
            }
        }
    }

    /** The counts last logged per server: a list read is logged when they change (2.2.5). */
    private val listCountsLogged = HashMap<String, String>()

    private fun logListCounts(client: Herdr?, serverId: String?, parsed: Int, ms: Long) {
        val raw = client?.lastListCounts?.raw
        val visible = panes.count { it.agent != null }
        val key = "$raw/$parsed/${panes.size}/$visible"
        if (serverId == null || listCountsLogged[serverId] == key) return
        listCountsLogged[serverId] = key
        com.billmongan.herdrdroid.diag.LinkDiag.stage(connectRun.toLong(), serverId, com.billmongan.herdrdroid.diag.LinkDiag.Stage.APPLY, "ok", ms,
            mapOf("raw" to raw, "parsed" to parsed, "shown" to panes.size, "visible" to visible, "backend" to client?.backend?.name?.lowercase()))
    }

    internal data class PanePreview(
        val server: String, val client: Herdr, val connection: Any, val pane: Pane,
        val capturedAt: Long, val text: String,
    )

    private val panePreviews = LinkedHashMap<String, PanePreview>()
    private val panePrefetchAttempts = mutableMapOf<String, Long>()
    private var panePrefetchJob: Job? = null
    private var panePrefetchOwner: PanePreview? = null
    private var lastPanePrefetchAt: Long? = null
    internal var openingPanePreview by mutableStateOf<PanePreview?>(null)

    private fun clearPanePrefetch() {
        paneReader.stop()
        panePrefetchJob?.cancel()
        panePrefetchOwner = null
        panePreviews.clear()
        panePrefetchAttempts.clear()
        openingPanePreview = null
        warningRefresh?.cancel()
        warningBatch = null
        lastWarningRefreshAt = null
    }

    private fun Pane.canPrefetch(client: Herdr) = agent != null &&
        (client.backend == Backend.CORE || scrollOffset == 0)

    private fun PanePreview.matches(now: Long): Boolean = foreground && !locked && canPoll &&
        current?.id == server && herdr === client && client.connectionIdentity === connection &&
        now - capturedAt < PANE_PREVIEW_TTL_MS && rawWorkPanes.any {
            it.sameCardOccupant(pane) && it.status == pane.status && it.canPrefetch(client)
        }

    /** Speculative only. Never go through the selected read, notification or input paths. */
    private fun schedulePanePrefetch(pollConnection: Any?) {
        val now = android.os.SystemClock.elapsedRealtime()
        panePreviews.values.removeAll { !it.matches(now) }
        if (openingPanePreview?.matches(now) == false) openingPanePreview = null
        if (panePrefetchOwner?.matches(now) == false) panePrefetchJob?.cancel()
        if (!foreground || locked || !canPoll || panePrefetchJob?.isCompleted == false) return
        if (lastPanePrefetchAt?.let { now - it < 3_000L } == true) return
        val h = herdr ?: return
        val sid = current?.id ?: return
        val connection = h.connectionIdentity ?: return
        if (connection !== pollConnection) return
        val selected = (screen as? Screen.Agent)?.paneId
        val eligible = rawWorkPanes.filter { it.id != selected && it.canPrefetch(h) }
        panePrefetchAttempts.keys.retainAll(eligible.map { it.id }.toSet())
        // 2.2.20: an agent waiting with no card kept for it goes first, so its question is ready when it is opened.
        fun wantsCard(p: Pane) = p.status == Status.NEEDS_YOU && cardCache.get(sid, p.id, p) == null &&
            panePrefetchAttempts[p.id].let { it == null || now - it >= PANE_PREVIEW_TTL_MS }
        // Visit least-recently tried panes first; on a tie, Needs you then Working.
        // Preserve that rotation even on a failed/blank read so one pane can't starve the others.
        val p = eligible.minWithOrNull(compareBy<Pane>({ !wantsCard(it) }, { panePrefetchAttempts[it.id] ?: -1L }, { it.status.ordinal })) ?: return
        val visit = paneVisit
        lastPanePrefetchAt = now
        panePrefetchAttempts[p.id] = now
        val owner = PanePreview(sid, h, connection, p, now, "")
        val modelSequence = ++modelReadSequence
        panePrefetchOwner = owner
        panePrefetchJob = viewModelScope.launch {
            if (paneVisit != visit || !owner.matches(android.os.SystemClock.elapsedRealtime())) return@launch
            // One short live viewport read on the existing fast channel, no reconnect or fallback.
            val text = try {
                h.readCardViewport(p.id, connection, timeoutSeconds = 1)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                return@launch
            }
            if (text.isBlank() || text.length > 8_192 || paneVisit != visit || !owner.matches(android.os.SystemClock.elapsedRealtime())) return@launch
            recordModelFooter(sid, p, text, modelSequence)
            onPaneText(sid, p, com.billmongan.herdrdroid.herdr.Occupant.of(p), text, now)
            panePreviews.remove(p.id)
            panePreviews[p.id] = owner.copy(text = text)
            if (panePreviews.size > 8) panePreviews.remove(panePreviews.keys.first())
        }
    }

    /** Display-only screen for the opening visit; never a source of CardTarget or question history. */
    internal fun prefetchedPaneText(paneId: String): String? = openingPanePreview?.takeIf {
        (screen as? Screen.Agent)?.paneId == paneId && it.pane.id == paneId && paneText.isEmpty() &&
            paneReadProblem == null && it.matches(android.os.SystemClock.elapsedRealtime())
    }?.text

    private fun takePanePreview(paneId: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val read = panePreviews.remove(paneId)?.takeIf { it.matches(now) }
        val preview = read ?: streamedPreview(paneId, now)
        openingPanePreview = preview
        if (preview == null) return
        // 2.2.2: the preview is the visit's first read for the question card too (shown read-only meanwhile).
        // 2.2.20: rows the stream keeps are there at every opening, so they are never a read of it: they confirm nothing,
        // and they never count towards a question that could not be read.
        if (read != null) prefetchedPaneText(paneId)?.let { t -> offerQuestionRead(current?.id, paneId, t, countRead = false) }
        viewModelScope.launch {
            delay(PANE_PREVIEW_TTL_MS - (now - preview.capturedAt))
            if (openingPanePreview === preview) openingPanePreview = null
        }
    }

    /** The pane's visible screen from the running stream, which says so when it changes (2.2.20). */
    private fun streamedPreview(paneId: String, now: Long): PanePreview? {
        val sid = current?.id ?: return null
        val h = herdr ?: return null
        val p = rawWorkPanes.firstOrNull { it.id == paneId } ?: return null
        val connection = paneReader.connection?.takeIf { paneReader.live(now) } ?: return null
        // Read by this stream, in the status the pane still has.
        val s = paneReader.screens.get(sid, p)?.takeIf { it.at >= paneReader.startedAt && it.listedStatus == (h.herdrStates[p.id] ?: p.status) } ?: return null
        val text = s.viewport?.joinToString("\n")?.takeIf { it.isNotBlank() && it.length <= 8_192 } ?: return null
        return PanePreview(sid, h, connection, p, paneReader.readAt(s, now), text).takeIf { it.matches(now) }
    }

    /** The Terminal view has its first live frame: the opening preview is over there (no pane read ends it in that view). */
    internal fun endOpeningPreview(paneId: String) {
        if (openingPanePreview?.pane?.id == paneId && terminalFrame(paneId) != null) openingPanePreview = null
    }

    private val PANE_PREVIEW_TTL_MS = 15_000L

    private var widgetSig = ""

    /** Saves what the home-screen widget shows and redraws it, when something changed. */
    private fun updateWidget(fresh: List<Pane>) {
        val s = current ?: return
        val agents = fresh.filter { it.agent != null }
        val pending = pendingMessagePaneIds(s.id)
        val lines = agents.sortedBy { paneAttention(it.status, it.id in pending) }.take(5).joinToString("\n") { p ->
            val mark = when (p.status) { Status.NEEDS_YOU -> "● "; Status.WORKING -> "◐ "; else -> "○ " }
            mark + p.agentName + (if (p.folder.isNotBlank()) " · " + p.folder else "") + " · " + com.billmongan.herdrdroid.ui.look(p.status, p.backgroundBusy, p.updatePrompt, chatDraft = p.id in pending).label
        }
        val needs = agents.count { it.status == Status.NEEDS_YOU }
        val working = agents.count { paneAttention(it.status, it.id in pending) == com.billmongan.herdrdroid.ui.PaneAttention.WORKING }
        val waiting = agents.count { paneAttention(it.status, it.id in pending) == com.billmongan.herdrdroid.ui.PaneAttention.PENDING }
        val openQuestions = questionsFeed.aggregator.openCount()
        val sig = "${s.id}|$needs|$waiting|$working|$openQuestions|$locked|$lines"
        if (sig == widgetSig) return
        widgetSig = sig
        prefs.widgetState = org.json.JSONObject().put("server", s.label).put("needs", needs).put("working", working)
            .put("pending", waiting).put("lines", lines).put("at", System.currentTimeMillis()).toString()
        runCatching { com.billmongan.herdrdroid.notify.AgentsWidget.update(getApplication()) }
        refreshWaitingSummaryAndTile()
    }

    /** Keep the quick-settings tile and the waiting summary notification current across feed and lock transitions. */
    internal fun refreshWaitingSummaryAndTile() {
        val app = getApplication<Application>()
        val agg = questionsFeed.aggregator
        com.billmongan.herdrdroid.notify.WaitingTileState.aggregator = agg
        com.billmongan.herdrdroid.notify.WaitingTileState.count = agg.openCount()
        runCatching {
            android.service.quicksettings.TileService.requestListeningState(
                app,
                android.content.ComponentName(app, com.billmongan.herdrdroid.notify.WaitingTile::class.java),
            )
        }
        // The vault can expire while Android has suspended the app. Hide the private body
        // before leaving and keep it hidden on feed updates until an unlocked return.
        val hideWhileAway = !foreground && (appLock || com.billmongan.herdrdroid.store.Vaults.deviceSecure(app))
        summaryOrigins.entries.removeAll { !it.value.liveSummary() }
        com.billmongan.herdrdroid.notify.Notify.postWaiting(
            app, agg,
            locked = locked || hideWhileAway || com.billmongan.herdrdroid.store.Vaults.locked(),
            originFor = ::waitingSummaryOrigin,
        )
    }

    /** Exact verified origin token for [e] in the waiting summary, bound to [e]'s own connection,
     * occupant and target. Kept separate from [alertOrigins] so watch-off polls do not drop a live
     * summary binding (release audit L1/L3 history). */
    private fun waitingSummaryOrigin(e: QuestionEntry): String? {
        val target = e.target as? CardTarget ?: return null
        val conn = e.source.connection ?: return null
        val pane = e.source.pane
        if (target.connection !== conn || target.server != e.source.serverId || target.pane.id != pane.id ||
            !target.pane.sameCardOccupant(pane) || !hasStableOccupant(pane) || pane.isProbe ||
            target.client.backend != Backend.TUI || !alertSourceCurrent(target.client, target.server, conn)
        ) return null
        val key = target.server to pane.id
        val origin = summaryOrigins.getOrPut(key) {
            AlertOrigin("summary:" + java.util.UUID.randomUUID(), pane, target.client, conn, e)
        }
        return origin.token.takeIf { !origin.used && origin.liveSummary() }
    }

    private fun AlertOrigin.liveSummary(): Boolean {
        val posted = summary ?: return false
        val live = questionsFeed.aggregator.entry(posted.key) ?: return false
        val target = live.target as? CardTarget ?: return false
        return !locked && !com.billmongan.herdrdroid.store.Vaults.locked() &&
            live.state == com.billmongan.herdrdroid.questions.EntryState.READY &&
            live.generation == posted.generation && live.prompt == posted.prompt &&
            live.source.serverId == posted.source.serverId && live.source.pane.id == pane.id &&
            pane.sameCardOccupant(live.source.pane) && live.source.connection === connection &&
            target.client === client && target.connection === connection && target.server == live.source.serverId &&
            target.pane.id == pane.id && target.pane.sameCardOccupant(pane) &&
            alertSourceCurrent(client, target.server, connection)
    }

    internal var modelReadSequence = 0L
    private val lastModelFooter = mutableMapOf<Pair<String, String>, Pair<Pane, Long>>()

    /**
     * 2.2.15 (Bill: a drawer row kept a model the pane no longer runs): a label read from a pane's footer
     * belongs to that occupant only. When another agent or session is in the pane now, the old label goes
     * at once, so the row shows nothing until this occupant's own footer names its model.
     */
    internal fun forgetReplacedModels(server: String, now: Collection<Pane>) {
        val gone = now.filter { p -> lastModelFooter[server to p.id]?.first?.let { !it.sameCardOccupant(p) } == true }.map { it.id }
        if (gone.isEmpty()) return
        gone.forEach { lastModelFooter.remove(server to it) }
        val old = if (server == current?.id) models else modelCache[server].orEmpty()
        val fresh = old - gone.toSet()
        if (fresh.size == old.size) return
        modelCache[server] = fresh
        if (server == current?.id) models = fresh else modelsVersion++
    }

    /** Only a footer that names a model can replace the current label. */
    internal fun recordModelFooterForPaneRead(server: String, pane: Pane, text: String, sequence: Long) = recordModelFooter(server, pane, text, sequence)

    private fun recordModelFooter(server: String, pane: Pane, text: String, sequence: Long) {
        val model = footerModel(pane.agent, com.billmongan.herdrdroid.herdr.stripAnsi(text)) ?: return
        val key = server to pane.id
        val last = lastModelFooter[key]
        if (last != null && sequence < last.second) return
        lastModelFooter[key] = pane to sequence
        val old = if (server == current?.id) models else modelCache[server].orEmpty()
        if (old[pane.id] == model) return
        val fresh = old + (pane.id to model)
        modelCache[server] = fresh
        if (server == current?.id) {
            models = fresh
            noteModels()
        } else modelsVersion++
    }

    private suspend fun refreshAnsweredModel(target: CardTarget, shown: Prompt) {
        // Read only a model dialog's acknowledged result, never use the highlighted choice as the label.
        if (!shown.question.lines().any { row ->
                Regex("""^\s*(?:(?:select|choose|change|switch)(?:\s+(?:to|a|the|your))*\s+models?\b|model\s+(?:selection|picker)\b)""",
                    RegexOption.IGNORE_CASE).containsMatchIn(row)
            }) return
        val h = target.client
        if (!target.isCurrent(h)) return
        val id = target.pane.id
        val sequence = ++modelReadSequence
        val fresh = quietly { client ->
            if (client !== h) return@quietly null
            val now = h.cardPane(id, target.connection) ?: return@quietly null
            if (!now.sameCardOccupant(target.pane) || now.scrollOffset != 0) return@quietly null
            h.readStyledViewport(id, target.connection, timeoutSeconds = 2)
        }
        if (fresh != null && target.isCurrent(h)) recordModelFooter(target.server, target.pane, fresh, sequence)
    }

    private var lastPreviewsAt = 0L
    private var lastWorkAt = 0L

    private data class WarningReading(val pane: Pane, val count: Int, val readAt: Long, val texts: List<String>?)
    private data class WarningBatch(
        val server: String, val client: Herdr, val connection: Any, val readings: Map<String, WarningReading>,
    )

    private var warningBatch by mutableStateOf<WarningBatch?>(null)
    private var warningRefresh: Job? = null
    private var lastWarningRefreshAt: Long? = null

    data class PaneWarningDetail(
        val text: String, val canDiagnose: Boolean, val actionLabel: String? = null, val actionGuidance: String? = null,
        val canSubmitAction: Boolean = false,
    )
    data class PaneWarningReview(
        val paneId: String,
        val warnings: List<PaneWarningDetail> = emptyList(),
        val issue: String? = null,
        val loading: Boolean = false,
        /** 2.2.13: the pane is working; the warning text is read (or its action sent) once it is idle. */
        val waitingForIdle: Boolean = false,
        /** 2.2.13: what the footer already says ("Codex reported 1 warning."), shown while the full text waits. */
        val summary: String? = null,
        /** 2.2.13: the warning whose action waits for the pane to be idle (Cancel drops it). */
        val queuedAction: String? = null,
        val dispatchingAction: Boolean = false,
    )

    /** How often a warning waiting for an idle pane checks again (2.2.13). */
    private val warningIdlePollMs = 1_500L

    private data class ReviewedWarnings(val target: CardTarget, val review: PaneWarningReview)
    private data class WarningDismissal(val pane: Pane, val count: Int, val texts: Set<String>)

    private var warningReview by mutableStateOf<ReviewedWarnings?>(null)
    private var warningRestart by mutableStateOf<Pair<CardTarget, PaneWarningDetail>?>(null)
    private var warningDismissals by mutableStateOf<Map<Pair<String, String>, WarningDismissal>>(emptyMap())
    private var warningPanelRead: Job? = null

    val paneWarningReview: PaneWarningReview? get() = warningReview?.takeIf {
        it.target.isCurrent(it.target.client)
    }?.review

    val warningRestartConfirmation: PaneWarningDetail? get() = warningRestart?.takeIf { (target, warning) ->
        target.isCurrent(target.client) && paneWarningReview?.warnings?.contains(warning) == true
    }?.second

    internal fun rawWarningFor(pane: Pane): Int? = warningReading(pane, current?.id)?.count?.takeIf { it > 0 }

    private fun warningReading(pane: Pane, server: String?): WarningReading? {
        if (server != current?.id || link != Link.CONNECTED || locked || pane.scrollOffset != 0) return null
        val batch = warningBatch ?: return null
        if (batch.server != server || batch.client !== herdr || batch.client.connectionIdentity !== batch.connection) return null
        return batch.readings[pane.id]?.takeIf {
            it.pane.sameCardOccupant(pane) && android.os.SystemClock.elapsedRealtime() - it.readAt < 60_000
        }
    }

    internal fun warningFor(pane: Pane, server: String? = current?.id): Int? {
        val serverId = server ?: return null
        val reading = warningReading(pane, serverId) ?: return null
        val hidden = warningDismissals[serverId to pane.id]?.takeIf {
            it.pane.sameCardOccupant(pane) && (reading.texts != null || it.count == reading.count)
        }?.texts.orEmpty()
        val count = reading.texts?.count { it !in hidden } ?: (reading.count - hidden.size)
        return count.takeIf { it > 0 }
    }

    private fun visibleWarningReview(target: CardTarget, texts: List<String>): PaneWarningReview {
        val hidden = warningDismissals[target.server to target.pane.id]
            ?.takeIf { it.pane.sameCardOccupant(target.pane) }?.texts.orEmpty()
        val details = texts.filterNot { it in hidden }.map { text ->
            val guide = paneWarningGuidance(target.pane.agent, text)
            PaneWarningDetail(text, false, guide?.label, guide?.instruction,
                canSubmitAction = paneWarningCommand(target.pane.agent, text) != null)
        }
        return PaneWarningReview(target.pane.id, details, issue = "No new warnings.".takeIf { details.isEmpty() })
    }

    fun openPaneWarnings(paneId: String) = openPaneWarnings(paneId) { target, allowed, canOpen ->
        target.client.readPaneWarnings(target.pane, target.connection, allowed, canOpen)
    }

    internal fun openPaneWarnings(paneId: String, read: suspend (CardTarget, () -> Boolean, () -> Boolean) -> PaneWarningResult) {
        if (warningPanelRead?.isActive == true) return
        val target = cardTarget(paneId) ?: return
        val key = target.server to paneId
        if (hasVisiblePaneWarnings(target.pane.agent)) {
            val reading = warningReading(target.pane, target.server)
            warningRestart = null
            warningReview = ReviewedWarnings(target, visibleWarningReview(target, reading?.texts.orEmpty()))
            return
        }
        // 2.2.13 (Bill: tapping the codex warning said "The pane is busy. Try again when it is idle."): a tap always
        // shows the warning. What the footer says shows at once; the full text is read once the pane is idle, and
        // until then the card says so (Close cancels the wait). Nothing is refused.
        val summary = warningFor(target.pane, target.server)?.let { count -> com.billmongan.herdrdroid.herdr.codexFooterWarningText(count) }
        val waiting = ReviewedWarnings(target, PaneWarningReview(paneId, loading = true, waitingForIdle = true, summary = summary))
        val loading = ReviewedWarnings(target, PaneWarningReview(paneId, loading = true, summary = summary))
        warningReview = loading
        warningRestart = null
        fun current() = warningReview === loading || warningReview === waiting
        // Closing the card stops polling, but an F2 transaction still needs its verified keep keys.
        fun allowed() = foreground && target.isCurrent(target.client) && !writeGate.isClosing(key) &&
            terminalLaneClear(target.server, paneId)
        fun show(review: PaneWarningReview) {
            if ((warningReview === loading || warningReview === waiting) && target.isCurrent(target.client))
                warningReview = ReviewedWarnings(target, review)
        }
        warningPanelRead = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            while (true) {
                if (!current() || !foreground || !target.isCurrent(target.client) || writeGate.isClosing(key)) return@launch
                val release = if (allowed()) paneDispatch.tryAcquire(key) else null
                if (release == null) {
                    warningReview = waiting
                    delay(warningIdlePollMs)
                    continue
                }
                val result = try {
                    warningReview = loading
                    read(target, ::allowed, ::current)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    PaneWarningResult.Unavailable("The warning panel could not be read. Open it in Terminal.")
                } finally {
                    release()
                }
                when (result) {
                    PaneWarningResult.Busy -> {
                        if (!current()) return@launch
                        warningReview = waiting
                        delay(warningIdlePollMs)
                    }
                    is PaneWarningResult.Unavailable -> { show(PaneWarningReview(paneId, issue = result.reason, summary = summary)); return@launch }
                    is PaneWarningResult.Ready -> {
                        if (!allowed() || warningReview !== loading) return@launch
                        val texts = result.warnings.distinct()
                        val previous = warningDismissals[key]?.takeIf { it.pane.sameCardOccupant(target.pane) }
                        val hidden = previous?.texts.orEmpty().intersect(texts.toSet())
                        if (hidden.isEmpty()) warningDismissals = warningDismissals - key
                        else warningDismissals = warningDismissals + (key to WarningDismissal(target.pane, texts.size, hidden))
                        val details = texts.filterNot { it in hidden }.map { text ->
                            PaneWarningDetail(text, target.pane.agent == "codex" &&
                                text.contains("diagnostic logs", ignoreCase = true) &&
                                text.contains("local database", ignoreCase = true))
                        }
                        show(PaneWarningReview(paneId, details, issue = "No undismissed warnings.".takeIf { details.isEmpty() }))
                        return@launch
                    }
                }
            }
        }
    }

    fun runPaneWarningAction(paneId: String, warning: String, onSubmitted: () -> Unit) =
        runPaneWarningAction(paneId, warning, onSubmitted) { target, allowed ->
            target.client.submitWarningCommand(target.pane, warning, target.connection, allowed)
        }

    internal fun runPaneWarningAction(
        paneId: String, warning: String, onSubmitted: () -> Unit = {},
        submit: suspend (CardTarget, () -> Boolean) -> Boolean,
    ) {
        if (warningPanelRead?.isActive == true) return
        val reviewed = warningReview ?: return
        val target = reviewed.target
        if (target.pane.id != paneId || reviewed.review.warnings.none { it.text == warning && it.canSubmitAction }) return
        val key = target.server to paneId
        // 2.2.13 (Bill: never refused): while the pane is busy, the action waits, shown as queued with Cancel, and
        // goes once the pane is idle, through the same checks (the warning and an empty composer, read fresh).
        val queued = reviewed.copy(review = reviewed.review.copy(queuedAction = warning, waitingForIdle = true, issue = null))
        val dispatching = reviewed.copy(review = reviewed.review.copy(dispatchingAction = true, issue = null))
        fun mine() = warningReview === reviewed || warningReview === queued || warningReview === dispatching
        fun current() = foreground && mine() && target.isCurrent(target.client) && !writeGate.isClosing(key)
        fun allowed() = current() && terminalLaneClear(target.server, paneId)
        fun report(issue: String) {
            if (mine() && target.isCurrent(target.client))
                warningReview = reviewed.copy(review = reviewed.review.copy(issue = issue))
        }
        if (!current()) return
        warningPanelRead = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            while (true) {
                if (!current()) return@launch
                val idle = pane(paneId)?.let { shownStatus(it, target.server) in setOf(Status.IDLE, Status.DONE) } == true
                val release = if (idle && allowed()) paneDispatch.tryAcquire(key) else null
                if (release == null) {
                    warningReview = queued
                    delay(warningIdlePollMs)
                    continue
                }
                warningReview = dispatching
                try {
                    if (submit(target, ::allowed)) {
                        if (current()) {
                            warningReview = null
                            warningRestart = null
                            onSubmitted()
                        }
                    } else {
                        val guidance = paneWarningGuidance(target.pane.agent, warning)?.instruction.orEmpty()
                        report("The warning or composer could not be verified. $guidance".trimEnd())
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: DeliveryUncertain) {
                    report("The warning command may have gone through. Check Terminal before trying again.")
                } catch (_: Exception) {
                    report("The pane could not be checked. Open Terminal to review the warning.")
                } finally {
                    release()
                }
                return@launch
            }
        }
    }

    /** 2.2.13: drops a warning action waiting for its pane to be idle; the warnings stay open. */
    fun cancelQueuedWarningAction() {
        val reviewed = warningReview ?: return
        if (reviewed.review.queuedAction == null) return
        warningPanelRead?.cancel()
        warningReview = reviewed.copy(review = reviewed.review.copy(queuedAction = null, waitingForIdle = false))
    }

    /** How one sign-in step ended, for the card to show. It never carries the code. */
    enum class LoginResult { SENT, NOT_SENT, MAYBE_SENT, BUSY }

    /**
     * 2.2.13 sign-in card: pastes the code and Enter, runs the harness's login command or presses its cancel key,
     * in [paneId] only. [code] is a credential: it is passed on once, never kept here, logged or put in a message.
     */
    internal fun runLoginAction(
        paneId: String, action: Herdr.LoginAction, shown: com.billmongan.herdrdroid.herdr.LoginPrompt,
        code: String? = null, onResult: (LoginResult) -> Unit,
    ) = runLoginAction(paneId, action, shown, code, onResult) { target, text, allowed ->
        target.client.submitLoginAction(target.pane, action, text, shown, target.connection, allowed)
    }

    internal fun runLoginAction(
        paneId: String, action: Herdr.LoginAction, shown: com.billmongan.herdrdroid.herdr.LoginPrompt,
        code: String?, onResult: (LoginResult) -> Unit,
        submit: suspend (CardTarget, String?, () -> Boolean) -> Boolean,
    ) = runGuardedPaneWrite(cardTarget(paneId), onResult) { t, allowed -> submit(t, code, allowed) }

    /** One guarded write into [target]'s pane (sign-in steps; 2.2.15 "!" command cards): foreground, current, lane clear, one at a time. */
    internal fun runGuardedPaneWrite(
        to: CardTarget?,
        onResult: (LoginResult) -> Unit,
        /** 2.2.20: the queued row this write is for, which does not hold its own pane. */
        queuedId: Long? = null,
        submit: suspend (CardTarget, () -> Boolean) -> Boolean,
    ) {
        val target = to ?: return onResult(LoginResult.NOT_SENT)
        val paneId = target.pane.id
        val key = target.server to paneId
        fun allowed(): Boolean {
            if (!foreground || writeGate.isClosing(key)) return false
            // 2.2.20: a queued row goes from any screen of the open server; what is typed on the phone meanwhile is not its concern.
            if (queuedId != null) return !locked && link == Link.CONNECTED && herdr === target.client && current?.id == target.server &&
                target.client.connectionIdentity === target.connection && promptLaneClear(target.server, paneId, allowComposerDraft = true, queuedId = queuedId) &&
                pane(paneId)?.let { it.sameCardOccupant(target.pane) && !it.isProbe } == true
            if (!terminalLaneClear(target.server, paneId)) return false
            return target.isCurrent(target.client)
        }
        if (!allowed()) return onResult(LoginResult.NOT_SENT)
        val immediate = paneDispatch.tryAcquire(key)
        viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            // 2.2.19 (Bill: Execute said the lane was busy, "but it wasn't", while Terminal view sent fine): a
            // background read or scan holds the lane for a moment. Like Terminal view's send and a card tap
            // (2.2.14), wait for it, bounded, then check again; only a lane that stays busy refuses.
            val release = immediate ?: kotlinx.coroutines.withTimeoutOrNull(answerLaneWaitMs) { paneDispatch.acquire(key) }
                ?: return@launch onResult(LoginResult.BUSY)
            val result = try {
                if (immediate == null && !allowed()) LoginResult.NOT_SENT
                else if (submit(target, ::allowed)) LoginResult.SENT else LoginResult.NOT_SENT
            } catch (c: CancellationException) {
                throw c
            } catch (_: DeliveryUncertain) {
                LoginResult.MAYBE_SENT
            } catch (_: Exception) {
                LoginResult.NOT_SENT
            } finally {
                release()
            }
            onResult(result)
        }
    }

    /**
     * 2.2.15 (Bill: "handles all agent updates robustly by asking the user and executing the update and restarting
     * when approved"): every update approved on a card, by server and pane, followed until the agent is back. One
     * approval starts exactly one follow; Retry is its own tap. The follow reads the pane every [updatePollMs], types
     * nothing while the update runs, and sends only the harness's documented resume launch, through
     * [Herdr.submitUpdateRestart], once the update said it worked and the pane is at its shell prompt.
     */
    internal var updateRuns by mutableStateOf<Map<Pair<String, String>, com.billmongan.herdrdroid.herdr.UpdateRun>>(emptyMap())
        private set
    @Volatile internal var updatePollMs = 1_500L
    internal var updateClock: () -> Long = { System.currentTimeMillis() }
    private val updateJobs = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, kotlinx.coroutines.Job>()
    /** How long the card says "back" before it goes by itself. */
    @Volatile internal var updateBackShownMs = 120_000L

    internal fun updateRunFor(paneId: String): com.billmongan.herdrdroid.herdr.UpdateRun? = current?.id?.let { updateRuns[it to paneId] }

    /** True while an approved update in [paneId] is still being followed (a second approval is refused). */
    internal fun updateFollowing(server: String, paneId: String): Boolean =
        updateRuns[server to paneId]?.let { !it.finished && !it.needsYou } == true

    private fun putUpdateRun(key: Pair<String, String>, run: com.billmongan.herdrdroid.herdr.UpdateRun?) {
        updateRuns = if (run == null) updateRuns - key else updateRuns + (key to run)
    }

    /** Called once the approving choice of an update card was delivered. */
    private fun beginUpdateFollow(target: CardTarget, offer: com.billmongan.herdrdroid.herdr.AgentUpdates.Offer) {
        val key = target.server to target.pane.id
        val run = com.billmongan.herdrdroid.herdr.UpdateRun.start(target.server, target.pane, offer, updateClock())
        com.billmongan.herdrdroid.diag.DiagLog.log("update", "${target.pane.id}: following ${offer.harness} update ${offer.from} -> ${offer.to}")
        putUpdateRun(key, run)
        followUpdate(target.client, target.connection, key)
    }

    private fun followUpdate(h: Herdr, connection: Any, key: Pair<String, String>) {
        updateJobs.remove(key)?.cancel()
        updateJobs[key] = viewModelScope.launch {
            val paneId = key.second
            while (true) {
                delay(updatePollMs)
                val run = updateRuns[key] ?: return@launch
                if (run.needsYou) return@launch
                if (run.finished) {
                    if (updateClock() - run.phaseAt >= updateBackShownMs) { putUpdateRun(key, null); return@launch }
                    continue
                }
                if (herdr !== h || h.connectionIdentity !== connection || link != Link.CONNECTED) {
                    putUpdateRun(key, run.restartFailed(updateClock(),
                        "The connection changed while the update ran. Open Terminal to check the pane, then Retry.", ""))
                    return@launch
                }
                val read = try {
                    h.cardPaneGuarded(paneId, connection)?.let { (live, _) ->
                        live to h.readStyledViewport(paneId, connection, timeoutSeconds = 3)
                    }
                } catch (c: CancellationException) { throw c } catch (_: Exception) { null } ?: continue
                val (live, screen) = read
                var next = run.step(screen, live.agent, live.status, live.terminalId, updateClock())
                if (next.phase == com.billmongan.herdrdroid.herdr.UpdatePhase.NEEDS_RESTART) {
                    putUpdateRun(key, next)
                    // The restart waits for the app to be open: nothing is typed into a pane from the background.
                    if (!foreground) continue
                    next = restartAfterUpdate(h, connection, key, live, next, screen)
                }
                if (next != run) {
                    if (next.phase != run.phase) com.billmongan.herdrdroid.diag.DiagLog.log("update", "$paneId: ${run.phase} -> ${next.phase}")
                    putUpdateRun(key, next)
                }
            }
        }
    }

    /** Refused restarts in a row before the card says so (the pane busy, the check not passing). */
    private val updateRestartRefusals = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Int>()

    private suspend fun restartAfterUpdate(
        h: Herdr, connection: Any, key: Pair<String, String>, live: Pane,
        run: com.billmongan.herdrdroid.herdr.UpdateRun, screen: String,
    ): com.billmongan.herdrdroid.herdr.UpdateRun {
        val release = paneDispatch.tryAcquire(key) ?: return run
        fun allowed() = foreground && herdr === h && h.connectionIdentity === connection && !writeGate.isClosing(key) &&
            updateRuns[key]?.phase == com.billmongan.herdrdroid.herdr.UpdatePhase.NEEDS_RESTART
        return try {
            when (val r = h.submitUpdateRestart(live, run, connection, ::allowed)) {
                Herdr.UpdateRestart.Started -> { updateRestartRefusals.remove(key); run.restarting(updateClock()) }
                is Herdr.UpdateRestart.Failed -> { updateRestartRefusals.remove(key); run.restartFailed(updateClock(), r.message, screen) }
                Herdr.UpdateRestart.NotSent -> {
                    val n = (updateRestartRefusals[key] ?: 0) + 1
                    updateRestartRefusals[key] = n
                    if (n >= 5) {
                        updateRestartRefusals.remove(key)
                        run.restartFailed(updateClock(), "The pane could not be checked at its shell prompt, so nothing was typed. " +
                            "Open Terminal to look, then Retry.", screen)
                    } else run
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: DeliveryUncertain) {
            // It may have gone: never typed again. The next reads look for the agent; a timeout says so.
            run.restarting(updateClock()).copy(note = "The restart may have gone through. Waiting for ${run.agentName}.")
        } catch (_: Exception) {
            run.restartFailed(updateClock(), "The restart could not be sent. Open Terminal to check the pane, then Retry.", screen)
        } finally {
            release()
        }
    }

    /**
     * Retry after a failed, stalled or unconfirmed update: only from a fresh read of the same terminal at its shell
     * prompt, where the resume launch brings the agent back to offer its update again. False when it cannot go now.
     */
    fun retryUpdate(paneId: String): Boolean {
        val target = cardTarget(paneId) ?: return false
        val key = target.server to paneId
        val run = updateRuns[key]?.takeIf { it.needsYou } ?: return false
        val h = target.client
        viewModelScope.launch {
            val screen = try {
                h.cardPaneGuarded(paneId, target.connection)?.takeIf { (live, _) ->
                    run.terminalId == null || live.terminalId == run.terminalId
                }?.let { h.readStyledViewport(paneId, target.connection, timeoutSeconds = 3) }
            } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            val next = screen?.let { run.retry(it, updateClock()) }
            if (next == null) {
                putUpdateRun(key, run.copy(note = "Retry needs the pane at its shell prompt. Open Terminal to check it."))
                return@launch
            }
            putUpdateRun(key, next)
            followUpdate(h, target.connection, key)
        }
        return true
    }

    /** 2.2.15: update notices tapped Not now, by server, pane and the notice row (a new notice shows again). */
    var updateNoticesDismissed by mutableStateOf<Set<Triple<String, String, String>>>(emptySet())
        private set

    internal fun updateNoticeDismissed(paneId: String, notice: com.billmongan.herdrdroid.herdr.AgentUpdates.Notice): Boolean =
        current?.id?.let { Triple(it, paneId, notice.row) in updateNoticesDismissed } == true

    /**
     * 2.2.15: the update notice the chat shows for [paneId] from [screenText] (the open pane's live read), or null:
     * only with no update followed there, the read current, the agent idle or done, and the notice not set aside.
     */
    internal fun updateNoticeFor(paneId: String, screenText: String, status: Status): com.billmongan.herdrdroid.herdr.AgentUpdates.Notice? {
        if (updateRunFor(paneId) != null || paneReadProblem != null || (status != Status.IDLE && status != Status.DONE)) return null
        val notice = com.billmongan.herdrdroid.herdr.AgentUpdates.notice(pane(paneId)?.agent, screenText) ?: return null
        return notice.takeUnless { updateNoticeDismissed(paneId, it) }
    }

    internal fun dismissUpdateNotice(paneId: String, notice: com.billmongan.herdrdroid.herdr.AgentUpdates.Notice) {
        val server = current?.id ?: return
        updateNoticesDismissed = updateNoticesDismissed + Triple(server, paneId, notice.row)
    }

    /**
     * 2.2.15: Restart to update on a restart-to-apply notice: the harness's quit command through
     * [Herdr.submitUpdateQuit], then the same follow as an approved update (shell prompt, resume launch, back).
     */
    internal fun approveUpdateNotice(paneId: String, notice: com.billmongan.herdrdroid.herdr.AgentUpdates.Notice, onResult: (LoginResult) -> Unit = {}) {
        val target = cardTarget(paneId) ?: return onResult(LoginResult.NOT_SENT)
        val key = target.server to paneId
        if (updateFollowing(target.server, paneId)) { flash(UPDATE_RUNNING_NOTE); return onResult(LoginResult.NOT_SENT) }
        fun allowed() = foreground && target.isCurrent(target.client) && terminalLaneClear(target.server, paneId) &&
            !writeGate.isClosing(key)
        if (!allowed()) return onResult(LoginResult.NOT_SENT)
        val release = paneDispatch.tryAcquire(key) ?: return onResult(LoginResult.BUSY)
        viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val result = try {
                if (target.client.submitUpdateQuit(target.pane, notice, target.connection, ::allowed)) LoginResult.SENT else LoginResult.NOT_SENT
            } catch (c: CancellationException) {
                throw c
            } catch (_: DeliveryUncertain) {
                LoginResult.MAYBE_SENT
            } catch (_: Exception) {
                LoginResult.NOT_SENT
            } finally {
                release()
            }
            if (result == LoginResult.SENT || result == LoginResult.MAYBE_SENT) {
                com.billmongan.herdrdroid.diag.DiagLog.log("update", "$paneId: quit ${notice.harness} to apply its update")
                putUpdateRun(key, com.billmongan.herdrdroid.herdr.UpdateRun.startRestart(target.server, target.pane, notice, updateClock()))
                followUpdate(target.client, target.connection, key)
            } else flash("Nothing was sent: the pane was not idle with an empty input box, or could not be checked.")
            onResult(result)
        }
    }

    /** Stops following (the card goes); the update itself, if still running, goes on in the terminal. */
    fun dismissUpdate(paneId: String) {
        val key = (current?.id ?: return) to paneId
        updateJobs.remove(key)?.cancel()
        updateRestartRefusals.remove(key)
        putUpdateRun(key, null)
    }

    fun closePaneWarnings() {
        if (warningReview?.review?.dispatchingAction == true) return
        // A read already opening the panel may finish its guarded cleanup while this chat is still current.
        warningReview = null
        warningRestart = null
    }

    fun dismissPaneWarning(paneId: String, text: String) {
        val reviewed = warningReview ?: return
        val target = reviewed.target
        val current = paneWarningReview?.takeIf { it.paneId == paneId } ?: return
        if (current.dispatchingAction || current.queuedAction != null) return
        if (current.warnings.none { it.text == text }) return
        val key = target.server to paneId
        val previous = warningDismissals[key]?.takeIf { it.pane.sameCardOccupant(target.pane) }?.texts.orEmpty()
        val count = rawWarningFor(target.pane) ?: (current.warnings.size + previous.size)
        warningDismissals = warningDismissals + (key to WarningDismissal(target.pane, count, previous + text))
        val remaining = current.warnings.filterNot { it.text == text }
        warningReview = reviewed.copy(review = current.copy(
            warnings = remaining, issue = "No undismissed warnings.".takeIf { remaining.isEmpty() },
        ))
        if (warningRestart?.second?.text == text) warningRestart = null
    }

    fun requestWarningRestart(paneId: String, text: String) {
        val reviewed = warningReview ?: return
        val warning = paneWarningReview?.takeIf { it.paneId == paneId }?.warnings
            ?.firstOrNull { it.text == text && it.canDiagnose } ?: return
        warningRestart = reviewed.target to warning
    }

    fun cancelWarningRestart() { warningRestart = null }

    /** This confirmation offers terminal guidance. No harness-independent in-place restart is available. */
    fun confirmWarningRestart(): Boolean {
        val (target, _) = warningRestart ?: return false
        val confirmedCurrent = warningRestartConfirmation != null && foreground &&
            terminalLaneClear(target.server, target.pane.id) && !writeGate.isClosing(target.server to target.pane.id)
        warningRestart = null
        return confirmedCurrent
    }

    private fun refreshWarnings(server: String, client: Herdr, snapshot: Collection<Pane>) {
        val connection = client.connectionIdentity ?: return
        if (client.backend != Backend.TUI || !foreground || locked || warningRefresh?.isActive == true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastWarningRefreshAt?.let { now - it < 15_000L } == true) return
        lastWarningRefreshAt = now
        fun currentRead() = foreground && !locked && link == Link.CONNECTED &&
            current?.id == server && herdr === client && client.connectionIdentity === connection
        val candidates = snapshot.filter {
            !it.isProbe && it.scrollOffset == 0 && (it.agent == "codex" || hasVisiblePaneWarnings(it.agent))
        }
        warningRefresh = viewModelScope.launch {
            val readings = mutableMapOf<String, WarningReading>()
            for (expected in candidates) {
                if (!currentRead()) return@launch
                val id = expected.id
                try {
                    kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                        val (before, digest) = client.cardPaneGuarded(id, connection) ?: return@withTimeoutOrNull
                        if (digest == null || !before.sameCardOccupant(expected)) return@withTimeoutOrNull
                        val viewport = client.readStyledViewport(id, connection, timeoutSeconds = 2)
                        val texts = if (hasVisiblePaneWarnings(expected.agent))
                            visiblePaneWarnings(expected.agent, viewport) else null
                        val count = texts?.size ?: paneWarningCount(expected.agent, viewport) ?: return@withTimeoutOrNull
                        val (after, afterDigest) = client.cardPaneGuarded(id, connection) ?: return@withTimeoutOrNull
                        if (digest == afterDigest && after.sameCardOccupant(expected)) {
                            readings[id] = WarningReading(after, count, android.os.SystemClock.elapsedRealtime(), texts)
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // A failed live read clears this pane's previous badge.
                }
            }
            if (currentRead()) {
                warningDismissals = warningDismissals.mapNotNull { (key, dismissed) ->
                    val revised = readings[key.second]?.takeIf { key.first == server }
                        ?: return@mapNotNull key to dismissed
                    if (!revised.pane.sameCardOccupant(dismissed.pane)) return@mapNotNull null
                    val texts = revised.texts
                    if (texts == null) {
                        (key to dismissed).takeIf { revised.count == dismissed.count }
                    } else {
                        val remaining = dismissed.texts.intersect(texts.toSet())
                        (key to WarningDismissal(revised.pane, revised.count, remaining)).takeIf { remaining.isNotEmpty() }
                    }
                }.toMap()
                warningBatch = WarningBatch(server, client, connection, readings)
                val open = warningReview
                if (open != null && warningPanelRead?.isActive != true && open.target.server == server &&
                    open.target.isCurrent(client)) {
                    val reading = readings[open.target.pane.id]
                    if (reading?.texts != null && reading.pane.sameCardOccupant(open.target.pane)) {
                        val revised = visibleWarningReview(open.target, reading.texts)
                        if (revised.warnings != open.review.warnings) {
                            warningReview = if (revised.warnings.isEmpty()) null else open.copy(review = revised)
                        }
                    }
                }
            }
        }
    }

    /**
     * 2.2.17: the occupant digest [com.billmongan.herdrdroid.herdr.StaleStatus] keys a pane's wait on, the
     * same fields as the card occupant check, so a reused pane id with a new occupant starts fresh.
     */
    private fun staleOccupant(p: Pane) =
        listOf(p.agent, p.sessionId, p.terminalId, p.tabId, p.workspaceId, p.cwd).joinToString("|")

    suspend fun refreshPreviews() {
        val server = current?.id ?: return
        val client = herdr ?: return
        val connection = client.connectionIdentity
        val snapshot = panes.associateBy { it.id }
        refreshWarnings(server, client, snapshot.values)
        val sequence = ++modelReadSequence
        fun currentRead() = current?.id == server && herdr === client && client.connectionIdentity === connection
        quietly { it.previews(snapshot.keys.toList()) }?.let { peeks ->
            if (!currentRead()) return
            // The last line of real output on each card, looking back past status chrome.
            previews = peeks.mapValues { (id, peek) ->
                val agent = snapshot[id]?.agent
                // Skip the agent's own footer too (the line its model is read from).
                peek.tail.lines().asReversed()
                    .filter { footerModel(agent, it) == null }
                    .map { com.billmongan.herdrdroid.ui.cardLine(it) }.firstOrNull { it.isNotBlank() } ?: ""
            }
            // 2.2.17: a working pane whose preview tail has not changed for 10 minutes is stale.
            // Keyed per server and per occupant, and pruned to the panes present, so a reused id (or a
            // reused id with a new occupant) cannot inherit an old mark.
            val stale = HashSet<String>()
            val keys = HashSet<String>()
            peeks.forEach { (id, peek) ->
                val p = snapshot[id] ?: return@forEach
                val occupant = staleOccupant(p)
                keys += "$server|$id|$occupant"
                if (staleStatus.offer(server, id, occupant, p.status, peek.tail)) stale.add("$server|$id")
            }
            staleStatus.retain(keys)
            stalePanes = stale
            val detected = com.billmongan.herdrdroid.herdr.draftPanes(peeks) { pane(it)?.agent }
            paneDrafts = detected
            serverPaneDrafts = serverPaneDrafts + (server to detected)
            forgetReplacedModels(server, snapshot.values)
            peeks.forEach { (id, peek) ->
                val expected = snapshot[id] ?: return@forEach
                val p = pane(id)?.takeIf { it.sameCardOccupant(expected) && (it.scrollOffset ?: 0) == 0 } ?: return@forEach
                recordModelFooter(server, p, peek.tail, sequence)
            }
        }
        // Claude can report the model in its own reply log, when the current screen has no footer.
        val unproven = snapshot.values.filter { p ->
            lastModelFooter[server to p.id]?.first?.sameCardOccupant(p) != true
        }
        quietly { it.logModels(unproven) }?.let { fromLog ->
            if (!currentRead()) return
            val applicable = fromLog.filterKeys { id ->
                val p = snapshot[id] ?: return@filterKeys false
                pane(id)?.sameCardOccupant(p) == true &&
                    lastModelFooter[server to id]?.first?.sameCardOccupant(p) != true
            }
            if (applicable.isNotEmpty()) { models = models + applicable; noteModels() }
        }
        refreshWorkCounts()
        refreshGit()
        if (currentRead()) { previewCache[server] = previews; modelCache[server] = models }
    }

    /** How many lines the alerts read, when made and when answered: the same both times (1.4.2). */
    private val NOTIFY_READ_LINES = 80

    /** 2.1.4: closing a usage dialog the app opened. */
    /** 2.2.1: between panel Esc presses; longer than Grok's and Claude's double-Esc window (800 ms). */
    internal val PANEL_SETTLE_MS = 1_200L

    /** Why the open pane's screen couldn't be read, when the last read failed (1.4.2); null after a good read. */
    var paneReadProblem by mutableStateOf<String?>(null)
        internal set

    @Volatile internal var paneReadSequence = 0L
    @Volatile internal var lastAppliedPaneRead = 0L

    /**
     * Counts pane reads that finished for the open pane (2.1.1). Parts of [cardTarget] are not
     * Compose state (the herdr client, its connection, which a reset leaves empty until the next
     * command), so a menu built from them would not change when they do. Reading this count makes
     * such a menu recompose after each read, the first included.
     */
    internal var paneReadsApplied by mutableStateOf(0L)

    internal data class OpenUsage(val server: String, val pane: String, val visit: Long, val client: Herdr, val agent: String, val overlay: UsageOverlay)
    internal var openUsage by mutableStateOf<OpenUsage?>(null)
    internal var closingUsage by mutableStateOf<OpenUsage?>(null)


    internal fun usageOverlayFor(paneId: String): OpenUsage? = usageOverlayForImpl(paneId)

    internal fun usageDismissInFlight(paneId: String): Boolean = usageDismissInFlightImpl(paneId)

    internal fun dismissUsage(usage: OpenUsage) = dismissUsageImpl(usage)

    // ---- 2.1.4: usage dialogs the app opened are closed, and checked closed -------------------

    private fun saveOpenedUsage(list: List<OpenedUsage>) = saveOpenedUsageImpl(list)

    private fun retryLeftOpenUsage() = retryLeftOpenUsageImpl()

    private fun noteSeenBtw(serverId: String?, paneId: String, live: OpenUsage?) = noteSeenBtwImpl(serverId, paneId, live)

    /** A usage dialog the app opened (a /usage sent from the composer) and hasn't confirmed closed. */
    internal data class OpenedUsage(val server: String, val pane: String, val agent: String, val at: Long, val failures: Int = 0,
        /** 2.1.4: the question of a /btw panel the app opened (null for a usage dialog). */
        val btw: String? = null)

    internal var openedUsage by mutableStateOf(loadOpenedUsage())
        internal set
    internal val closingAppUsage = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** The pane whose terminal view is showing a usage dialog the app opened, while you look at it. */
    @Volatile internal var usageViewPane: Pair<String, String>? = null




    /** True while a usage dialog the app opened in [paneId] (on the open server) isn't confirmed closed. */
    internal fun usageLeftOpen(paneId: String): Boolean = usageLeftOpenImpl(paneId)

    /** The chat shows (true) or stops showing (false) the terminal view of a usage dialog it opened. */
    internal fun usageViewShown(paneId: String, shown: Boolean) = usageViewShownImpl(paneId, shown)

    /**
     * Closes the usage dialog the app opened in [paneId] and confirms it closed ([closeUsageAndVerify]):
     * at most two Esc presses (2.2.1; three before), each only for its known layout and at least
     * [PANEL_SETTLE_MS] apart, so they never land inside Grok's or Claude's double-Esc window, and
     * nothing else typed. It runs in the
     * pane's dispatch lane, so no other app action on that pane runs meanwhile, and NonCancellable, so
     * leaving the screen or the app doesn't stop it halfway. When it can't confirm the close, the record
     * stays (the next check or send tries again first) and the chat shows a pane notice.
     */
    internal fun closeAppUsage(paneId: String, why: String, automatic: Boolean = true, expectedConnection: Any? = null): Job? = closeAppUsageImpl(paneId, why, automatic, expectedConnection)

    // ---- 2.2.1: informational panels over the composer, for every agent ----------------------

    /** (server/pane) keys whose panel close is running. */
    internal val closingPanels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Failed automatic closes per (server/pane); after one, only a Close panel tap tries again. */
    internal val panelCloseFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** (server/pane/visit) keys already closed once on opening the pane. */
    internal val panelOpenCloses = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** (server/pane/visit) keys whose first shown read was taken: only that read closes a panel on opening. */
    internal val panelVisitsRead = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** Why the last close of a panel in (server/pane) didn't finish, for its card. */
    internal var panelCloseProblems by mutableStateOf<Map<String, String>>(emptyMap())
        internal set

    internal fun panelCloseProblem(paneId: String): String? = panelCloseProblemImpl(paneId)



    /**
     * Closes an informational panel in [paneId] on [server] and confirms the composer is back
     * ([closePanelAndVerify], 2.2.1): at most two Esc presses, each only for a positively identified
     * panel and only after the server read the same frame twice, in the pane's dispatch lane, and
     * NonCancellable. When it can't confirm, the pane's card says so and offers Close panel and
     * Show terminal. Null when nothing was started (not the open server, already closing, or an
     * automatic close that already failed once).
     */
    internal fun closeInfoPanel(server: String, paneId: String, why: String, automatic: Boolean = true): Job? = closeInfoPanelImpl(server, paneId, why, automatic)






    /** Keeps a /btw exchange in the pane's chat history (2.1.4). */
    internal fun recordBtw(server: String, paneId: String, read: com.billmongan.herdrdroid.herdr.BtwRead) = recordBtwImpl(server, paneId, read)

    /** The last /btw panel seen in each pane ("server|pane"), to keep one opened in the terminal once it is steady. */
    internal val lastBtwSeen = java.util.concurrent.ConcurrentHashMap<String, com.billmongan.herdrdroid.herdr.BtwOverlay>()



    /**
     * 2.2.12 crash fix, the backstop for AgentScreen's read loops: [read] (a screen read) runs, and any
     * exception other than cancellation is logged and shown as "the screen couldn't be read" for the
     * open pane instead of reaching the main thread and killing the app.
     */
    internal suspend fun guardScreenRead(paneId: String, read: suspend () -> Unit) = guardScreenReadImpl(paneId, read)

    suspend fun readPane(paneId: String, forceLive: Boolean = false) = readPaneImpl(paneId, forceLive)


    internal val paneDraftAction by lazy { com.billmongan.herdrdroid.herdr.PaneDraftAction(paneDispatch, writeGate) }

    /** Send draft: Enter once, after the same checks as any write (2.1.0). Only on a tap. */
    internal fun sendPaneDraft(shown: PaneDraftShown) = sendPaneDraftImpl(shown)

    /** Clear draft: Backspace only, after the user confirmed (2.1.0). Only on a tap. */
    internal fun clearPaneDraft(shown: PaneDraftShown) = clearPaneDraftImpl(shown)

    internal val lastPromptSig = mutableMapOf<String, String>()

    internal val paneVisit: Long get() = chatVisit.revision
    private var paneOpenedAt = 0L
    private var chatShownVisit = -1L

    fun openPane(paneId: String, why: String = "tap") {
        current?.id?.let { prefs.lastAgent = "$it|$paneId" }
        val from = (screen as? Screen.Agent)?.paneId
        if (from == paneId) chatVisit.reopen()
        paneOpenedAt = android.os.SystemClock.elapsedRealtime()
        if (from != null && from != paneId) com.billmongan.herdrdroid.diag.DiagLog.log("nav", "agent view $from -> $paneId ($why)")
        seenInApp["${current?.id}|$paneId"] = System.currentTimeMillis()
        saveSeen()
        paneText = ""
        carriedAnswer = null
        paneTextAt = 0L
        clippedCardRead = null
        styledCardRead = null
        current?.id?.let { questionRescanNotes = questionRescanNotes - "$it|$paneId" }
        paneTextPane = paneId
        paneTextTarget = null
        openCodeComposerTarget = null
        codexSteeringTarget = null
        piLiveQuestion = null
        paneReadProblem = null
        openUsage = null
        paneDraft = null
        draftReadFor = null
        current?.id?.let { questions(it, paneId) }
        // 2.2.2: reopening the pane whose log already answered in this app run (its alert, its drawer
        // row) keeps that answer: the chat, or the screen view of a pane with no log, shows at once.
        val logKnown = transcriptPane == paneId && transcriptState != TranscriptMode.UNKNOWN
        resetTranscript(paneId)
        screen = Screen.Agent(paneId)
        if (logKnown) transcriptAnsweredVisit = paneVisit
        // 2.2.0: the new visit's view waits for settled reads; the pane's last good view shows meanwhile.
        settleGate.reset(settleKey(current?.id, paneId, paneVisit))
        paneViewSettled = false
        transcriptGaveUp = false
        transcriptWaitReads = 0
        transcriptSlowReads = 0
        takePanePreview(paneId)
        // 2.2.12: this visit's token exists now. A cached stale reading that a reopen finds unchanged never
        // reaches the changed-session branch of applyTranscript, so the poll is armed here too.
        pollStaleHerdr(paneId)
    }

    // ---- Confirmed question cards (2.2.2) --------------------------------------------------------

    internal val questionConfirm = com.billmongan.herdrdroid.herdr.QuestionConfirm()
    /** 2.2.20: whether the open pane's question is still being read, read, or proven unreadable ([questionState]). */
    internal val questionReads = com.billmongan.herdrdroid.herdr.QuestionReads()
    internal var openQuestion by mutableStateOf<OpenQuestion?>(null)

    /** Each pane's last read verdict and the card it was for, "server|pane" to decision; memory only. */
    internal val cardDecisions = androidx.compose.runtime.mutableStateMapOf<String, com.billmongan.herdrdroid.herdr.CardDecision>()
    /** 2.2.19: the tool calls waiting in each pane's subagent logs, "server|pane" ([completeFromSubagentLog]). */
    internal val subagentTools = java.util.concurrent.ConcurrentHashMap<String, SubagentTools>()
    /** 2.2.19: "server|pane" to the refusal that armed the pane's raw-key answer panel ([com.billmongan.herdrdroid.ui.ChatRawAnswer]). */
    internal val rawAnswerArmed = androidx.compose.runtime.mutableStateMapOf<String, String>()

    /** The status the open pane's card is read with: what the pane shows (2.2.2: the same for the card and its confirmation). */
    /** Only a successful screen read for the current Codex occupant may explain a stale wait. */
    internal fun codexActivityViewport(paneId: String): String? = codexActivityViewportImpl(paneId)


    /**
     * The card [text] shows for [paneId], before confirmation (2.2.2): pi's verified live question, or
     * the screen parsed with the pane's shown status. The screen and the read path both use this, so
     * the card confirmed is the card drawn.
     */
    internal data class ClippedCardRead(val target: CardTarget, val text: String, val prompt: Prompt)
    internal var clippedCardRead by mutableStateOf<ClippedCardRead?>(null)
    internal data class StyledCardRead(val target: CardTarget, val text: String, val styled: String)
    internal var styledCardRead by mutableStateOf<StyledCardRead?>(null)


    internal fun cardParse(paneId: String, text: String): Prompt? = cardParseImpl(paneId, text)

    /**
     * The card to show for [parsed], read from the open pane's screen with [cardParse] (2.2.2): [parsed]
     * once the reads confirmed it, else a neutral card with no options or keys (or, for a question
     * whose dialog never proved itself, the card that says it couldn't be read).
     */
    fun questionCardFor(paneId: String, parsed: Prompt?, agent: String, screenText: String? = null): Prompt? = questionCardForImpl(paneId, parsed, agent, screenText)


    /**
     * Whether [target]'s open card is still being read (2.2.2): Chat shows "Reading it…" (or that it
     * couldn't read the question) for the card its screen parses to. Voice sends nothing then.
     */
    internal fun voiceCardStillReading(target: CardTarget): Boolean = voiceCardStillReadingImpl(target)


    // ---- Settled view on a pane switch (2.2.0) ------------------------------------------------

    internal val settleGate = com.billmongan.herdrdroid.herdr.SettleGate()
    internal fun settleKey(serverId: String?, paneId: String, visit: Long) = "$serverId|$paneId|$visit"

    /** False while the open pane's first reads after a switch are held until they settle. */
    var paneViewSettled by mutableStateOf(true)
        internal set

    /** The visit whose chat log has answered (loaded, or said there is none); -1 for none yet. */
    private var transcriptAnsweredVisit by mutableStateOf(-1L)

    /** The chat log reader failed to run [com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES] times this visit (2.2.2). */
    internal var transcriptGaveUp by mutableStateOf(false)
        private set
    private var transcriptWaitReads = 0
    /** A chat log read is running (2.2.2), and the settled screen reads taken while it ran this visit. */
    private var transcriptReadInFlight = false
    private var transcriptSlowReads = 0

    /** Each pane's last settled screen, "server|pane" to text; memory only, a few panes. */
    private val settledScreens = LinkedHashMap<String, String>()

    internal fun noteSettledScreen(serverId: String?, paneId: String, text: String, visit: Long) {
        val key = "$serverId|$paneId"
        settledScreens.remove(key)
        settledScreens[key] = text
        if (settledScreens.size > 12) settledScreens.remove(settledScreens.keys.first())
        // 2.2.2: a log read that hangs (it can wait on its 60 s timeout) gives way to the screen view
        // after a bounded number of settled screen reads taken while it runs.
        if (hasTranscriptReader(paneId) && transcriptReadInFlight && transcriptAnsweredVisit != visit && !transcriptGaveUp &&
            ++transcriptSlowReads >= com.billmongan.herdrdroid.herdr.TRANSCRIPT_SLOW_READS) {
            transcriptGaveUp = true
            com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: the log reader is still running after $transcriptSlowReads screen reads; showing the screen view")
        }
    }

    /**
     * The pane's last settled screen, display only, while this visit's first reads are held and
     * nothing has been read yet (2.2.0). Never a source of a card, a target or question history.
     */
    internal fun heldScreenText(paneId: String): String? = settledScreens["${current?.id}|$paneId"]?.takeIf {
        !paneViewSettled && (screen as? Screen.Agent)?.paneId == paneId && paneTextPane == paneId && paneText.isEmpty() && paneReadProblem == null
    }

    /** True while the open pane shows its last good view and its fresh one is still settling (2.2.0). */
    fun paneUpdating(paneId: String): Boolean = (screen as? Screen.Agent)?.paneId == paneId && paneReadProblem == null &&
        (!paneViewSettled || (hasTranscriptReader(paneId) && transcriptState == TranscriptMode.ON && transcriptAnsweredVisit != paneVisit))

    /**
     * Whether the screen view may show for [paneId] (2.2.0): not while an agent with a chat log is
     * still waiting for that log's first answer this visit, which showed the terminal-parsed view
     * for a moment before the chat replaced it.
     */
    fun screenViewReady(paneId: String): Boolean = com.billmongan.herdrdroid.herdr.screenViewAllowed(
        hasTranscriptReader(paneId), transcriptAnsweredVisit == paneVisit, transcriptGaveUp)

    // ---- Structured conversations ------------------------------------------------------------

    internal val readers = setOf("claude", "codex", "pi", "omp", "grok", "opencode", "hermes", "copilot", "vibe", "kiro", "muse", "agy", "freehand", "junie")

    fun hasTranscriptReader(paneId: String) = com.billmongan.herdrdroid.herdr.ruleAgent(pane(paneId)?.agent) in readers

    fun resetTranscript(paneId: String) {
        settleHermesResume(paneId)
        if (transcriptPane == paneId) {
            if (hermesRebindHold.containsKey(ck(paneId)) && transcriptItems.isNotEmpty()) {
                blankTranscript(paneId)
            }
            return
        }
        // Keep the chat being left, so going back to it is instant.
        stashOpenChat()
        transcriptPane = paneId
        transcriptOwner = null
        // An expired Hermes resume hid this chat until a read of herdr's session lands. Do not
        // put the old one back from the cache while sends are still held for that rebind.
        if (hermesRebindHold.containsKey(ck(paneId))) {
            blankTranscript(paneId)
            return
        }
        val c = cachedChat(paneId)
        if (c != null) {
            // Read ahead on connect (or kept from before): shown at once, then caught up from its cursor.
            transcriptCursor = c.cursor
            transcriptItems = c.items
            transcriptTimes = c.times
            transcriptLogTimes = c.logTimes
            // A chat kept before 1.4.3 has no item times: read it again from the start, so every item
            // gets its log time before questions are placed among them (1.4.3, from review).
            if (c.items.isNotEmpty() && c.times.isEmpty()) transcriptCursor = ""
            transcriptSeen = c.seen
            transcriptShown = c.shown
            transcriptMore = c.more
            transcriptTitle = c.title
            transcriptStart = c.start
            transcriptFile = c.file
            transcriptState = TranscriptMode.ON
            return
        }
        transcriptCursor = ""
        transcriptItems = emptyList()
        transcriptTimes = emptyMap()
        transcriptLogTimes = emptyMap()
        transcriptSeen = emptyMap()
        transcriptShown = emptyMap()
        transcriptMore = false
        transcriptTitle = null
        transcriptStart = -1L
        transcriptFile = null
        transcriptState = if (hasTranscriptReader(paneId)) TranscriptMode.UNKNOWN else TranscriptMode.OFF
    }

    /**
     * Grok's times on its screen (2.1.4): the open chat's messages that Grok shows a time for, and that
     * have no time of their own yet, take it as their label.
     */
    fun noteScreenClocks(paneId: String, screen: String) {
        if (transcriptPane != paneId || transcriptItems.isEmpty() || com.billmongan.herdrdroid.herdr.canonicalAgent(pane(paneId)?.agent.orEmpty()) != "grok") return
        val found = com.billmongan.herdrdroid.herdr.GrokClock.match(transcriptItems, screen, seenNow(), hostTzMinutes())
            .filterKeys { it !in transcriptLogTimes }
        if (found.isEmpty()) return
        transcriptLogTimes = transcriptLogTimes + found
        current?.id?.let { sid ->
            val c = openChatNow(paneId)
            transcriptCache[ck(paneId)] = c
            if (transcriptCursor.isNotEmpty()) persistChat(sid, paneId, c)
        }
    }

    /** When the app first saw each message on a pane's screen, "server|pane" to key to time (2.1.4). */
    private val screenSeen = androidx.compose.runtime.mutableStateMapOf<String, Map<String, Long>>()
    private fun screenPane(paneId: String) = "$paneId#screen"

    /** The first-seen times of the messages on [paneId]'s screen view (2.1.4); read only, for drawing. */
    fun screenTimesFor(paneId: String): Map<String, Long> = current?.id?.let { screenSeen["$it|$paneId"] }.orEmpty()

    /**
     * Gives the messages on [paneId]'s screen that have no first-seen time one (2.1.4), and keeps them
     * on the phone. The kept times are loaded from the phone the first time.
     */
    fun noteScreenSeen(paneId: String, msgs: List<com.billmongan.herdrdroid.herdr.ScreenTimes.Msg>) {
        val sid = current?.id ?: return
        if (msgs.isEmpty()) return
        val held = screenSeen["$sid|$paneId"]
        val before = held ?: runCatching { chatStore?.load(sid, screenPane(paneId))?.shown }.getOrNull().orEmpty()
        val next = com.billmongan.herdrdroid.herdr.ScreenTimes.stamp(before, msgs, System.currentTimeMillis())
        if (held == null || next !== before) screenSeen["$sid|$paneId"] = next
        if (next === before) return
        persistChat(sid, screenPane(paneId), CachedChat(emptyList(), "", false, null, agent = pane(paneId)?.agent?.lowercase(), shown = next))
    }

    /** Every chat read so far, per server and pane; kept until the app exits, and on the phone (1.2.9). */
    private val transcriptCache = java.util.concurrent.ConcurrentHashMap<String, CachedChat>()
    private fun ck(paneId: String) = "${current?.id}|$paneId"

    /** The chats kept in the app's private storage, sealed with a Keystore key; null if that can't be set up. */
    private val realChatStore: com.billmongan.herdrdroid.transcript.ChatStore? by lazy {
        runCatching {
            com.billmongan.herdrdroid.transcript.ChatStore(java.io.File(getApplication<Application>().noBackupFilesDir, "chats"),
                { b, ad -> com.billmongan.herdrdroid.store.ChatVault.seal(b, ad) }, { b, ad -> com.billmongan.herdrdroid.store.ChatVault.open(b, ad) },
                { com.billmongan.herdrdroid.store.ChatVault.isBound(it) })
        }.getOrNull()
    }
    internal var chatStoreForTest: com.billmongan.herdrdroid.transcript.ChatStore? = null
    private val chatStore: com.billmongan.herdrdroid.transcript.ChatStore? get() = chatStoreForTest ?: realChatStore
    private val persistedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The panes each server had at the last clean-up of its kept chats. */
    private val keptIds = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** Writes a chat to the phone's storage, off the main thread. */
    /** Saves of kept chats and questions, one at a time in the order they were asked (1.3.2). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val saveLane = Dispatchers.IO.limitedParallelism(1)
    internal var saveLaneForTest: CoroutineDispatcher? = null
    private val chatSaveDispatcher: CoroutineDispatcher get() = saveLaneForTest ?: saveLane
    /** The newest save asked for, per file: an older one still waiting is dropped (1.3.2, from a code review). */
    private val saveGen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val saveCounter = java.util.concurrent.atomic.AtomicLong()
    /** In-memory disk-restore fence kept while a persisted-chat eviction is still queued on [chatSaveDispatcher]. */
    private val chatDiskEvicting = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Per-key monotonic generation of the latest persisted-chat eviction, retained after fence lift. */
    private val chatDiskEvictEpoch = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun persistChat(serverId: String, paneId: String, chat: CachedChat) {
        val ckKey = "$serverId|$paneId"
        persistedAt[ckKey] = System.currentTimeMillis()
        val key = "chat|$serverId|$paneId"
        val gen = saveCounter.incrementAndGet().also { saveGen[key] = it }
        viewModelScope.launch(chatSaveDispatcher) {
            if (saveGen[key] == gen) {
                val saved = chatStore?.save(serverId, paneId, chat) ?: true
                if (saved) chatDiskEvicting.compute(ckKey) { _, cur -> if (cur != null && cur < gen) null else cur }
            }
        }
    }

    // ---- Question history (1.3.0) -----------------------------------------------------------------

    /** Each pane's questions, "server|pane" to oldest first; kept on the phone beside its chat. */
    private val questionLogs = androidx.compose.runtime.mutableStateMapOf<String, List<com.billmongan.herdrdroid.transcript.QuestionItem>>()
    /** Reads in a row that showed no question while one was open (one miss can be the screen redrawing). */
    private val questionMisses = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** The open server's question history for [paneId], for the chat (read only; [openPane] loads it). */
    fun questionsFor(paneId: String): List<com.billmongan.herdrdroid.transcript.QuestionItem> =
        questionLogs["${current?.id}|$paneId"] ?: emptyList()

    /** The pane's question history, loaded from the phone the first time. */
    private fun questions(serverId: String, paneId: String): List<com.billmongan.herdrdroid.transcript.QuestionItem> =
        loadedQuestions(serverId, paneId) ?: emptyList()

    /**
     * The pane's question history as it is on the phone: loaded (and kept in memory) when it opens,
     * an empty one when there is none yet, and null when a history exists but can't be opened now
     * (locked, or a Keystore or disk error). Null is never cached, so an empty list is never saved
     * over a real history (1.3.2, from a code review: a stale lock check let that happen).
     */
    internal fun loadedQuestions(serverId: String, paneId: String): List<com.billmongan.herdrdroid.transcript.QuestionItem>? {
        val k = "$serverId|$paneId"
        questionLogs[k]?.let { return it }
        val store = chatStore ?: return null
        val got = store.loadQuestions(serverId, paneId)
        if (got == null && store.hasQuestions(serverId, paneId)) return null
        return (got ?: emptyList()).also { questionLogs[k] = it }
    }

    internal fun putQuestions(serverId: String, paneId: String, qs: List<com.billmongan.herdrdroid.transcript.QuestionItem>) {
        questionLogs["$serverId|$paneId"] = qs
        val key = "q|$serverId|$paneId"
        val gen = saveCounter.incrementAndGet().also { saveGen[key] = it }
        viewModelScope.launch(saveLane) { if (saveGen[key] == gen) chatStore?.saveQuestions(serverId, paneId, qs) }
    }

    /** The newest log item of the pane's chat, which a question seen now is shown after. */
    internal fun questionAnchor(serverId: String, paneId: String): String? =
        if (serverId == current?.id && transcriptPane == paneId) transcriptItems.lastOrNull()?.key
        else transcriptCache["$serverId|$paneId"]?.items?.lastOrNull()?.key

    /**
     * Records what a read of the pane's screen showed: a question card adds or updates its record;
     * no card twice in a row while one is open settles it (answered, answered elsewhere, dismissed).
     */
    internal fun observeQuestion(serverId: String, paneId: String, p: com.billmongan.herdrdroid.herdr.Prompt?, status: Status?, agent: String?, screenText: String? = null, verifiedGone: Boolean = false) {
        val k = "$serverId|$paneId"
        // While the history can't be read (locked, or unreadable now), questions aren't recorded (1.3.1, 1.3.2).
        val log = loadedQuestions(serverId, paneId) ?: return
        val now = System.currentTimeMillis()
        // Only a card with options is a question to keep; "This agent is waiting for you." with none is not.
        val card = p?.takeIf { it.choices.isNotEmpty() }
        if (card != null) {
            questionMisses[k] = 0
            // A pane with no readable log keeps the screen just before the question (1.4.3).
            val keepScreen = screenText?.takeIf { pane(paneId)?.agent?.lowercase() !in readers }
            val next = com.billmongan.herdrdroid.transcript.QuestionLog.seen(log, card, agent, questionAnchor(serverId, paneId), now, keepScreen)
            if (next != log) putQuestions(serverId, paneId, next)
            return
        }
        if (log.lastOrNull()?.state != com.billmongan.herdrdroid.transcript.QState.OPEN) return
        val misses = (questionMisses[k] ?: 0) + 1
        questionMisses[k] = misses
        if (verifiedGone || misses >= 2) putQuestions(serverId, paneId, com.billmongan.herdrdroid.transcript.QuestionLog.gone(log, status == Status.WORKING, now))
    }

    /** Records the answer the app sent to the pane's open question: an option, typed text, or a key. */
    fun noteAnswer(paneId: String, p: com.billmongan.herdrdroid.herdr.Prompt?, answer: String, serverId: String? = current?.id) {
        val sid = serverId ?: return
        val log = loadedQuestions(sid, paneId) ?: return
        val next = com.billmongan.herdrdroid.transcript.QuestionLog.answered(log, p, answer)
        if (next != log) putQuestions(sid, paneId, next)
    }

    /**
     * The chat kept for [paneId] on the open server: in memory, or else from the phone's storage.
     * A copy made for another agent than the one now in the pane is dropped.
     */
    private fun cachedChat(paneId: String): CachedChat? {
        val sid = current?.id ?: return null
        val ckKey = ck(paneId)
        val agent = pane(paneId)?.agent?.lowercase()
        val evictBefore = chatDiskEvictEpoch[ckKey]
        val c = transcriptCache[ckKey]
            ?: if (chatDiskEvicting.containsKey(ckKey)) null
            else chatStore?.load(sid, paneId)
                ?.takeUnless { chatDiskEvicting.containsKey(ckKey) || chatDiskEvictEpoch[ckKey] != evictBefore }
                ?.also { transcriptCache[ckKey] = it }
        if (c != null && c.agent != null && agent != null && c.agent != agent) {
            forgetChat(sid, paneId)
            return null
        }
        return c
    }

    private fun clearPersistedChat(serverId: String, paneId: String, questions: Boolean = true) {
        val ckKey = "$serverId|$paneId"
        persistedAt.remove(ckKey)
        val key = "chat|$serverId|$paneId"
        val gen = saveCounter.incrementAndGet().also { saveGen[key] = it }
        chatDiskEvictEpoch[ckKey] = gen
        chatDiskEvicting[ckKey] = gen
        viewModelScope.launch(chatSaveDispatcher) {
            val removed = try {
                if (saveGen[key] == gen) chatStore?.remove(serverId, paneId, questions = questions) ?: true else false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: clearing saved chat failed: ${e.message ?: e.javaClass.simpleName}")
                false
            }
            if (removed) chatDiskEvicting.remove(ckKey, gen)
        }
    }

    private fun forgetChat(serverId: String, paneId: String) {
        transcriptCache.remove("$serverId|$paneId")
        questionLogs.remove("$serverId|$paneId")
        clearPersistedChat(serverId, paneId)
    }

    /** The open chat as it is now. */
    private fun openChatNow(paneId: String) = CachedChat(transcriptItems, transcriptCursor, transcriptMore, transcriptTitle,
        transcriptStart, transcriptFile, pane(paneId)?.agent?.lowercase(), transcriptTimes, transcriptSeen, transcriptLogTimes, transcriptShown)

    /** Keeps the open chat, in memory and on the phone, before it is left (another agent, a reconnect, a server switch). */
    private fun stashOpenChat() {
        val old = transcriptPane ?: return
        val sid = current?.id ?: return
        if (hermesRebindHold.containsKey(ck(old)) || hermesResumeWait.containsKey(ck(old))) return
        if (transcriptState != TranscriptMode.ON || transcriptCursor.isEmpty()) return
        val c = openChatNow(old)
        transcriptCache[ck(old)] = c
        persistChat(sid, old, c)
    }

    /**
     * Drops the chats of panes that closed, or whose agent changed, after a pane list read; and
     * catches up, in the background, the kept chat of an agent whose status just changed, so it is
     * current when you go back to it.
     */
    private fun maintainChats(before: Map<String, Pane>, fresh: List<Pane>) {
        val sid = current?.id ?: return
        val ids = fresh.map { it.id }.toSet()
        for (k in transcriptCache.keys.filter { it.startsWith("$sid|") }) {
            val pid = k.removePrefix("$sid|")
            val p = fresh.firstOrNull { it.id == pid }
            val c = transcriptCache[k] ?: continue
            if (p == null || (p.agent != null && c.agent != null && p.agent.lowercase() != c.agent)) {
                com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$pid: ${if (p == null) "pane closed" else "agent changed"}; its kept chat is dropped")
                forgetChat(sid, pid)
            }
        }
        if (keptIds[sid] != ids) {
            keptIds[sid] = ids
            // A pane's screen times (2.1.4) are kept beside its chat, and go with it.
            viewModelScope.launch(Dispatchers.IO) { chatStore?.keepOnly(sid, ids + ids.map(::screenPane)) }
        }
        for (p in fresh) {
            val was = before[p.id] ?: continue
            if (was.status == p.status || p.id == transcriptPane || !hasTranscriptReader(p.id)) continue
            val key = "$sid|${p.id}"
            if (hermesResumeWait.containsKey(key) || hermesRebindHold.containsKey(key)) continue
            val c = transcriptCache[ck(p.id)] ?: continue
            viewModelScope.launch { catchUp(sid, p, c) }
        }
    }

    /** Reads what was added to a kept chat's log since its cursor and folds it in. */
    internal suspend fun catchUp(sid: String, p: Pane, c: CachedChat) {
        val key = "$sid|${p.id}"
        settleHermesResume(p.id)
        if (current?.id != sid || transcriptPane == p.id ||
            hermesResumeWait.containsKey(key) || hermesRebindHold.containsKey(key)
        ) return
        val currentPane = pane(p.id)?.takeIf { logSeat(it) == logSeat(p) && it.sessionId == p.sessionId } ?: return
        val reading = paneForLogRead(currentPane)
        val bound = logBound(currentPane, reading)
        val r = quietly { it.transcript(reading, c.cursor, transcriptScript) } ?: return
        settleHermesResume(p.id)
        if (!r.ok || current?.id != sid || transcriptPane == p.id ||
            hermesResumeWait.containsKey(key) || hermesRebindHold.containsKey(key) ||
            transcriptCache[key] !== c || !logBoundCurrent(p.id, bound)
        ) return
        val next = mergeRead(c, r)
        transcriptCache[key] = next
        persistChat(sid, p.id, next)
        readBangCards(sid, currentPane, next)
    }

    /** 2.2.20: the commands a chat read in the background asks you to run; one asked more than a day ago is not news. */
    private fun readBangCards(sid: String, p: Pane, c: CachedChat) =
        readBangCards(sid, p, c.items) { r -> (c.logTimes[r.item] ?: 0L) > seenNow() - 86_400_000L }

    /** Folds a background read in, its computer clock noted first so the app's own times use it (1.4.3, from review). */
    private fun mergeRead(c: CachedChat, r: com.billmongan.herdrdroid.transcript.TranscriptRead): CachedChat {
        noteHostClock(r)
        return c.withRead(r, seenNow())
    }

    /** Now on the open server's computer clock: the app's own time for items its log gives none (1.4.3). */
    private fun seenNow(): Long = System.currentTimeMillis() - hostOffsetMs()
    /** Each server's last previews and models, so its cards show at once when it's opened again. */
    private val previewCache = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    private val modelCache = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    private var prefetchJob: Job? = null

    /**
     * Reads every agent's chat in the background right after connecting, newest-status first, so
     * opening an agent shows its conversation at once. Memory only; cleared on a server switch.
     */
    internal fun prefetchChats() {
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            // Read for this server only: a read finishing after a switch must not land under the new one.
            val sid = current?.id
            val order = listOf(Status.NEEDS_YOU, Status.WORKING, Status.DONE, Status.IDLE, Status.UNKNOWN)
            for (p in panes.filter { hasTranscriptReader(it.id) }.sortedBy { order.indexOf(it.status) }) {
                settleHermesResume(p.id)
                if (transcriptPane == p.id || hermesResumeWait.containsKey(ck(p.id)) || hermesRebindHold.containsKey(ck(p.id))) continue
                // A chat kept from before (this run, or on the phone) is only caught up from its cursor.
                val ckKey = ck(p.id)
                val evictBefore = chatDiskEvictEpoch[ckKey]
                val cachedBefore = transcriptCache[ckKey]
                val loadedFromDisk = if (cachedBefore != null || chatDiskEvicting.containsKey(ckKey)) null
                else withContext(Dispatchers.IO) {
                    if (chatDiskEvicting.containsKey(ckKey) || chatDiskEvictEpoch[ckKey] != evictBefore) null
                    else chatStore?.load(sid ?: return@withContext null, p.id)
                }?.takeIf {
                    !chatDiskEvicting.containsKey(ckKey) &&
                        chatDiskEvictEpoch[ckKey] == evictBefore &&
                        (it.agent == null || p.agent == null || it.agent == p.agent.lowercase())
                }
                if (current?.id != sid) return@launch
                settleHermesResume(p.id)
                if (transcriptPane == p.id || hermesResumeWait.containsKey(ck(p.id)) || hermesRebindHold.containsKey(ck(p.id))) continue
                if (chatDiskEvicting.containsKey(ckKey) || chatDiskEvictEpoch[ckKey] != evictBefore) continue
                val curPane = pane(p.id)?.takeIf { logSeat(it) == logSeat(p) && it.sessionId == p.sessionId } ?: continue
                val cachedAfterDisk = transcriptCache[ckKey]
                val kept: CachedChat? = when {
                    cachedAfterDisk !== cachedBefore -> cachedAfterDisk
                    cachedBefore != null -> cachedBefore
                    loadedFromDisk != null -> {
                        transcriptCache[ckKey] = loadedFromDisk
                        loadedFromDisk
                    }
                    else -> null
                }
                val expectedCache = kept
                val reading = paneForLogRead(curPane)
                val bound = logBound(curPane, reading)
                // A kept chat with no item times (from before 1.4.3) is read again from the start (1.4.3).
                val r = quietly { it.transcript(reading, kept?.takeIf { k -> k.times.isNotEmpty() || k.items.isEmpty() }?.cursor ?: "", transcriptScript) } ?: continue
                if (current?.id != sid) return@launch
                settleHermesResume(p.id)
                if (!r.ok || transcriptPane == p.id || hermesResumeWait.containsKey(ck(p.id)) ||
                    hermesRebindHold.containsKey(ck(p.id)) ||
                    chatDiskEvicting.containsKey(ckKey) || chatDiskEvictEpoch[ckKey] != evictBefore ||
                    transcriptCache[ckKey] !== expectedCache || !logBoundCurrent(p.id, bound)
                ) continue
                val base = kept ?: CachedChat(emptyList(), "", false, null, -1L, null, p.agent?.lowercase())
                val next = mergeRead(base, if (kept == null) r.copy(reset = true) else r)
                transcriptCache[ckKey] = next
                if (sid != null && (kept == null || r.reset || r.items.isNotEmpty())) persistChat(sid, p.id, next)
            }
        }
    }

    /** Reads what the pane's agent added to its session log since the last read. */
    suspend fun readTranscript(paneId: String, allowBackground: Boolean = false): Boolean {
        // Only the agent on screen: a loop left over from the agent you just left must not switch
        // the chat back to it (that showed its history, and its title, on the new agent).
        if ((screen as? Screen.Agent)?.paneId != paneId) return false
        if (pane(paneId) == null) return false
        // Clock expiry switches the followed session here, before this read is aimed, so the result
        // cannot land on the session the chat just stopped showing.
        settleHermesResume(paneId)
        val p = pane(paneId) ?: return false
        resetTranscript(paneId)
        val visit = paneVisit
        val client = herdr
        val cursor = transcriptCursor
        transcriptReadInFlight = true
        val reading = paneForLogRead(p)
        val bound = logBound(p, reading)
        val r = try { quietly(allowBackground) { it.transcript(reading, cursor, transcriptScript) } } finally { transcriptReadInFlight = false }
        if (r == null) {
            com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: the log reader didn't run (${p.agent}, link $link)")
            settleHermesResume(paneId)
            // 2.2.2: a reader that keeps failing to run this visit shows the screen view instead (counted
            // in the reader's own answers, not in screen reads, which came in faster than a slow log).
            if (paneVisit == visit && herdr === client && (screen as? Screen.Agent)?.paneId == paneId &&
                logBoundCurrent(paneId, bound) && transcriptAnsweredVisit != visit && !transcriptGaveUp &&
                ++transcriptWaitReads >= com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES) {
                transcriptGaveUp = true
                com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: the log reader failed $transcriptWaitReads times; showing the screen view")
                if (transcriptItems.isEmpty() && hermesRebindHold.containsKey(ck(paneId))) {
                    transcriptState = TranscriptMode.OFF
                    releaseHermesRebind(paneId, bound)
                }
            }
            return false
        }
        settleHermesResume(paneId)
        if (paneVisit != visit || herdr !== client || transcriptCursor != cursor ||
            (screen as? Screen.Agent)?.paneId != paneId ||
            !logBoundCurrent(paneId, bound)) return false
        applyTranscript(paneId, r, bound)
        return r.ok
    }

    /**
     * Where a followed log line is applied. Immediate, so a caller already on the main thread
     * (a test, or the open chat) is not parked waiting for that same thread. Tests replace it.
     */
    internal var transcriptApplyDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate

    /** Clock for a follow's "ended at once" check. Tests move it; the app uses the wall clock. */
    internal var transcriptClock: () -> Long = { System.currentTimeMillis() }

    /** A follow that is still open after this is stopped, and the chat polls instead. */
    internal var transcriptFollowBoundMs = 150_000L

    /**
     * Streams the open pane's log for up to two minutes (the reader's follow mode), applying each
     * change as it arrives. Only while the app is in front. True when a stream ran; false when it
     * couldn't start, so the caller polls instead. The stream is cancelled when this coroutine is,
     * and [transcriptFollowBoundMs] stops one that never ends.
     */
    suspend fun followTranscript(paneId: String): Boolean {
        if (pane(paneId) == null) return false
        settleHermesResume(paneId)
        val p = pane(paneId) ?: return false
        val h = herdr ?: return false
        val visit = paneVisit
        if (!foreground || link != Link.CONNECTED || transcriptPane != paneId || (screen as? Screen.Agent)?.paneId != paneId) return false
        val started = transcriptClock()
        var got = false
        val reading = paneForLogRead(p)
        val bound = logBound(p, reading)
        val ok = try {
            withTimeout(transcriptFollowBoundMs) {
                h.followTranscript(reading, transcriptCursor, transcriptScript, 120) { r ->
                    withContext(transcriptApplyDispatcher) {
                        ensureActive()
                        settleHermesResume(paneId)
                        // Switched away: end this stream now rather than let it run on for minutes.
                        if (herdr !== h || paneVisit != visit || transcriptPane != paneId ||
                            (screen as? Screen.Agent)?.paneId != paneId ||
                            !logBoundCurrent(paneId, bound))
                            throw kotlinx.coroutines.CancellationException("switched agents or sessions")
                        got = true
                        applyTranscript(paneId, r, bound)
                    }
                }
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The session changed, or the bound fired. Leaving the screen still cancels the caller.
            if (e is TimeoutCancellationException || e.message == "switched agents or sessions") false
            else throw e
        } catch (_: Exception) {
            false
        }
        // A stream that ended at once without any read didn't work here; poll instead.
        return ok && (got || transcriptClock() - started > 5_000)
    }

    private fun applyTranscript(paneId: String, r: com.billmongan.herdrdroid.transcript.TranscriptRead, bound: LogBound) {
        if (transcriptPane != paneId) return
        // 2.2.0: the log answered for this visit (with its chat or with none), so the view may settle.
        if ((screen as? Screen.Agent)?.paneId == paneId) transcriptAnsweredVisit = paneVisit
        if (!r.ok) {
            // Why the chat view stays off is worth a line in the diagnostics (1.4.1).
            if (transcriptItems.isEmpty()) {
                com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: no chat view (${pane(paneId)?.agent}): ${r.why}")
                transcriptState = TranscriptMode.OFF
                if (hermesRebindHold.containsKey(ck(paneId))) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: Hermes log unavailable during rebind (${r.why}); showing screen view")
                    releaseHermesRebind(paneId, bound)
                }
            }
            // A kept cursor the reader can't use any more: read the whole log next time, keeping
            // what is shown until it arrives (1.2.9).
            else if (transcriptCursor.isNotEmpty()) {
                com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: the reader couldn't continue from the kept cursor (${r.why}); reading the log again")
                transcriptCursor = ""
            }
            return
        }
        // Another session or file starts its times afresh: its keys start over (1.4.3, from review).
        if (r.reset && Transcript.sessionOf(transcriptCursor) != Transcript.sessionOf(r.cursor)) {
            transcriptTimes = emptyMap(); transcriptSeen = emptyMap()
            transcriptLogTimes = emptyMap(); transcriptShown = emptyMap()
        } else if (r.reset) {
            // The same session read again: a key whose item changed (a rewritten log) loses its old times.
            val fresh = Transcript.merge(emptyList(), r.items, true)
            transcriptTimes = Transcript.keptAcrossReset(transcriptTimes, transcriptItems, fresh)
            transcriptSeen = Transcript.keptAcrossReset(transcriptSeen, transcriptItems, fresh)
            transcriptLogTimes = Transcript.keptAcrossReset(transcriptLogTimes, transcriptItems, fresh)
            transcriptShown = Transcript.keptAcrossReset(transcriptShown, transcriptItems, fresh)
        }
        transcriptCursor = r.cursor
        transcriptOwner = bound
        noteHostClock(r)
        if (r.reset || r.items.isNotEmpty()) {
            transcriptItems = Transcript.merge(transcriptItems, r.items, r.reset)
            // Log times where the log has them; otherwise, for a live read's new items, when the app
            // first saw them, kept across reloads. A bulk read makes none up (1.4.3).
            val recorded = Transcript.timesOf(r.items)
            // Labels also take the times the reader found in the agent's other files (2.1.4); questions don't.
            transcriptLogTimes = (transcriptLogTimes + Transcript.labelTimesOf(r.items)).filterKeys(Transcript.keysOfItems(transcriptItems)::contains)
            val logged = transcriptTimes + recorded
            transcriptTimes = if (r.reset) logged else Transcript.stampSeen(logged, transcriptItems, seenNow(), Transcript.keysOf(r.items))
            transcriptSeen = Transcript.markSeen(transcriptSeen, transcriptItems, Transcript.keysOf(r.items), transcriptTimes, seenNow(), bulk = r.reset)
            transcriptShown = Transcript.stampShown(transcriptShown, transcriptItems, transcriptLogTimes, transcriptTimes, seenNow())
        }
        if (r.reset) {
            transcriptMore = r.more
            transcriptStart = runCatching { org.json.JSONObject(r.cursor).optLong("start", -1L) }.getOrDefault(-1L)
            transcriptFile = runCatching { org.json.JSONObject(r.cursor).optString("file").ifBlank { null } }.getOrNull()
        }
        r.title?.let { transcriptTitle = it }
        // 2.2.0: the session the terminal is really in, as the reader found it (the chat already follows it).
        val liveKey = ck(paneId)
        if (r.live != null && liveSessions[liveKey] != r.live) {
            val plan = com.billmongan.herdrdroid.herdr.SessionRefresh.plan(liveSessions[liveKey], r.live)
            liveSessions = liveSessions + (liveKey to r.live)
            // 2.2.12: the terminal moved to another session (a fresh restart): the chat kept for the old one
            // goes, and the new one is read from its start without any action.
            if (plan.dropOldChat) {
                current?.id?.let { forgetChat(it, paneId) }
                if (!r.reset) {
                    transcriptItems = emptyList(); transcriptTimes = emptyMap(); transcriptLogTimes = emptyMap()
                    transcriptSeen = emptyMap(); transcriptShown = emptyMap(); transcriptCursor = ""
                    rebindSoon(paneId)
                }
            }
            if (plan.pollHerdr) pollStaleHerdr(paneId) else staleJobs.remove(liveKey)?.second?.cancel()
        }
        transcriptState = TranscriptMode.ON
        releaseHermesRebind(paneId, bound)
        if (chatShownVisit != paneVisit) {
            chatShownVisit = paneVisit
            com.billmongan.herdrdroid.diag.DiagLog.log("chat", "$paneId: first log refresh in ${android.os.SystemClock.elapsedRealtime() - paneOpenedAt} ms")
        }
        // Keep the open chat current in memory, and on the phone every few seconds while it changes.
        if ((r.reset || r.items.isNotEmpty()) &&
            !hermesResumeWait.containsKey(ck(paneId)) && !hermesRebindHold.containsKey(ck(paneId))
        ) current?.id?.let { sid ->
            val c = openChatNow(paneId)
            transcriptCache[ck(paneId)] = c
            if (System.currentTimeMillis() - (persistedAt["$sid|$paneId"] ?: 0L) > 4_000L) {
                persistChat(sid, paneId, c)
            }
        }
        lastSent?.let { (pid, text) ->
            val want = text.filterNot { it.isWhitespace() }.take(60)
            if (pid == paneId && transcriptItems.takeLast(16).any { it is UserItem && com.billmongan.herdrdroid.herdr.hermesTypedTextOf(it.text).filterNot { c -> c.isWhitespace() }.take(60) == want }) {
                lastSentMark = null
            }
        }
        // Each message sent from the phone stays on screen until the agent's log has it.
        val mine = pendingSends.filter { it.isFor(current?.id, paneId) }
        if (mine.isNotEmpty()) {
            // A slash command is logged as a note naming it ("/model opus" shows as "model opus" or
            // "/model opus"), not as your message: a note that came in after it was sent clears it.
            val notes = transcriptItems.takeLast(30).filterIsInstance<com.billmongan.herdrdroid.transcript.NoteItem>().map { norm(it.text.removePrefix("/")) }
            // A send still waiting (1.4.4) was never typed: a copy of it in the log is another message (from Grok's review).
            val seen = mine.filter { p -> !p.waiting && !p.awaitingLink && (
                sameTextCount(p.text) > p.seenBefore ||
                    (p.text.startsWith("/") && notes.any { n -> n.startsWith(norm(p.text.removePrefix("/").substringBefore(' '))) }))
            }
            // Safety net: an agent that is idle again has taken every message queued before it went
            // idle, so anything sent more than ten seconds ago is no longer waiting.
            val idle = pane(paneId)?.status.let { it == Status.IDLE || it == Status.DONE }
            val now = System.currentTimeMillis()
            // An agent that is idle again has taken everything queued before; a message it still
            // doesn't show more than ten seconds after it was sent was not delivered. It stays,
            // marked, with Resend and Dismiss, instead of disappearing.
            // A send still waiting for the input line to clear (1.4.4) was never typed, so it can't be stale.
            val stale = if (idle) mine.filter { it !in seen && !it.removable && now - it.at > 10_000 } else emptyList()
            if (stale.isNotEmpty()) com.billmongan.herdrdroid.diag.DiagLog.log("pending", "${stale.size} sent message(s) not in the agent's log after it went idle: marked as not seen")
            if (seen.isNotEmpty() || stale.isNotEmpty()) {
                pendingSends = pendingSends.filter { it !in seen }.map { if (it in stale) it.copy(undelivered = true) else it }
            }
            // 2.2.15: a send reported as possibly sent that the agent's log now shows: the warning resolves
            // by itself, with a quiet line instead of leaving Bill to check.
            seen.filter { it.undelivered }.forEach { c ->
                val sid = c.serverId ?: return@forEach
                sendNotices = sendNotices.filterNot { it.serverId == sid && it.paneId == c.paneId }
                noteRecovery(sid, c.paneId, "Confirmed: the agent's log shows your message.", clearAfterMs = 10_000L)
            }
        }
    }

    // -- Earlier history ---------------------------------------------------------------------------

    /** Where the shown part of the log begins (a byte offset in [transcriptFile]); -1 when unknown. */
    private var transcriptStart = -1L
    private var transcriptFile: String? = null
    var loadingEarlier by mutableStateOf(false)
        private set

    /** True when the open chat's log can be read further back (logs kept as files). */
    val canLoadEarlier: Boolean get() = transcriptMore && transcriptStart > 0 && transcriptFile != null

    /** Reads the 1.5 MB of the log before what is shown and adds it at the top of the chat. */
    fun loadEarlier(paneId: String) {
        val p = pane(paneId) ?: return
        val file = transcriptFile ?: return
        if (loadingEarlier || transcriptStart <= 0) return
        loadingEarlier = true
        viewModelScope.launch {
            try {
                // The same session as on screen (1.3.0, from a code review): pin the shown file and keep the
                // live cursor's pin fields, or the reader opens the newest session for the folder instead.
                val live = runCatching { org.json.JSONObject(transcriptCursor) }.getOrNull()
                val cur = org.json.JSONObject().put("file", file).put("earlier", transcriptStart).put("pin", live?.optString("pin")?.ifBlank { null } ?: file)
                    .apply { for (k in listOf("pin_sid", "db")) live?.optString(k)?.ifBlank { null }?.let { put(k, it) } }.toString()
                val r = quietly { it.transcript(p, cur, transcriptScript) } ?: return@launch
                if (!r.ok || transcriptPane != paneId) return@launch
                val older = Transcript.merge(emptyList(), r.items, true)
                val have = transcriptItems.map { it.key }.toSet()
                transcriptItems = older.filter { it.key !in have } + transcriptItems
                val recorded = Transcript.timesOf(r.items)
                transcriptLogTimes = (Transcript.labelTimesOf(r.items) + transcriptLogTimes).filterKeys(Transcript.keysOfItems(transcriptItems)::contains)
                transcriptTimes = recorded + transcriptTimes
                transcriptSeen = Transcript.markSeen(transcriptSeen, transcriptItems, Transcript.keysOf(r.items), transcriptTimes, seenNow(), bulk = true)
                transcriptShown = Transcript.stampShown(transcriptShown, transcriptItems, transcriptLogTimes, transcriptTimes, seenNow())
                transcriptStart = runCatching { org.json.JSONObject(r.cursor).optLong("start", 0L) }.getOrDefault(0L)
                transcriptMore = r.more
            } finally {
                loadingEarlier = false
            }
        }
    }

    /** A message sent from this phone that the agent's log doesn't show yet (queued, or steering). */
    data class PendingSend(val id: Long, val paneId: String, val text: String, val at: Long, val seenBefore: Int, val undelivered: Boolean = false,
                           /** Why it was held instead of sent (1.4.0: someone is typing in that pane); Resend sends it anyway. */
                           val held: String? = null,
                           /** Held, and being retried quietly until the input line is clear (1.4.4). */
                           val waiting: Boolean = false,
                           val awaitingLink: Boolean = false,
                           internal val hermesTarget: Pane? = null,
                           /** 2.2.20: what the last tap on this row (Send immediately, Edit, Remove) could not do, shown on the row. */
                           val said: String? = null,
                           /** The server the pane is on (2.1.1): pane ids repeat across servers. */
                           val serverId: String? = null,
                           /** 2.2.8: a message queued behind a question, for its pane's occupant only (see [BoundSend]). */
                           internal val bound: BoundSend? = null,
                           internal val recipient: Pane? = null,
                           internal val onDelivered: () -> Unit = {}) {
        internal fun stashFailed(uncertain: Boolean) = copy(
            waiting = false, undelivered = true,
            held = if (uncertain) MAY_HAVE_SENT else "the send failed after saving the draft",
        )

        val canResend: Boolean get() = undelivered && !waiting && !awaitingLink
        val removable: Boolean get() = waiting || awaitingLink || undelivered

        /** This send is for [paneId] on [server], never a pane with the same id on another server. */
        fun isFor(server: String?, paneId: String): Boolean = this.paneId == paneId && serverId == server
    }

    fun removableSendsFor(paneId: String): List<PendingSend> =
        pendingSends.filter { it.isFor(current?.id, paneId) && it.removable }

    /** 2.2.20: nothing can reach the computer now (no link yet, or it is being made again). */
    internal val linkDown: Boolean get() = link != Link.CONNECTED || herdr == null

    /** A tap on a held message with the link down (2.2.20): its row already says it waits for the connection, so an older reason goes. */
    private fun keepForLink(id: Long) {
        pendingSends = pendingSends.map { if (it.id == id) it.copy(said = null) else it }
    }

    /**
     * Force send immediately on a held message. 2.2.19 (Bill, 2026-12-17: "Force send immediately is still greyed out
     * please fix in 2.2.19"): the button is never grey, so every refusal here says why and keeps the message; a blocked
     * status is judged once more by a read made at the tap, since Chat's status or screen can be old.
     */
    fun forceSendPending(id: Long) = forceSendPending(id, null)

    /** [asked] is the pane a 2.2.20 loss question named; the confirmation runs every check of the first tap again on it. */
    private fun forceSendPending(id: Long, asked: Pane?) {
        val p = pendingSends.firstOrNull { it.id == id && it.removable } ?: return
        if (id in typingHeld) return sayOnRow(id, ON_ITS_WAY)
        if (sentOrWriting(id)) return sayOnRow(id, JUST_SENT)
        if (linkDown) {
            if (p.undelivered) sayOnRow(id, "Not sent: not connected. The message stays here until the link is back.")
            else keepForLink(id)
            return
        }
        // A send for another server's pane is never resent here, where the same pane id names another pane (2.1.1).
        if (p.serverId != current?.id) return
        // A pane that isn't listed keeps the message, with its Resend (1.4.4, from Grok's review).
        val target = pane(p.paneId) ?: run {
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${p.paneId}: Resend while the pane isn't listed; kept")
            sayOnRow(id, PANE_NOT_LISTED)
            return
        }
        if (target.status == Status.WORKING && !takesInputDuringBackgroundWork(target.agent))
            return sayOnRow(id, "Not sent: ${target.agentName} takes no input while it works. The message stays here.")
        if (p.bound != null && boundMoved(p.bound, target.id)) {
            if (!p.bound.keepRow || !p.bound.state.denied) dismissPending(id)
            refuseBound(p.bound, p.serverId, id)
            return
        }
        // 2.2.20: written for another agent than the one there now: back to the message box.
        if (p.bound == null && p.recipient.otherHarness(target)) return refuseBound(BoundSend(checkNotNull(p.recipient), p.text), p.serverId, id)
        if (p.hermesTarget?.sameCardOccupant(target) == false) return sayOnRow(id, "Not sent: the pane has another agent now. The message stays here.")
        if (asked != null && !asked.sameCardOccupant(target)) return sayOnRow(id, "Not sent: the pane has another agent now. The message stays here.")
        if (waitingForHermesComposer(target.id)) return sayOnRow(id, "Waiting for Hermes to return to its composer after Usage.")
        if (hasPendingQuestion(target)) return forceSendAfterFreshRead(p, target, asked != null)
        // 2.2.20: Oh My Pi and Copilot clear the box first, so the box is read at this tap, not taken from the last card.
        if (asked == null && com.billmongan.herdrdroid.herdr.AgentComposers.clearKey(target.agent) != null) return forceSendAfterFreshRead(p, target, false)
        forceSendHeld(p, target, asked != null)
    }

    /** Held sends whose Force send is waiting on its fresh read, so a second tap does not send twice (2.2.19). */
    private val forceReads = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /** The app locked while a tap's read was on its way (2.2.19): nothing is typed behind the lock. */
    private val LOCKED_KEPT = "Not sent: HerdrDroid is locked. The message stays here."

    private fun forceSendAfterFreshRead(p: PendingSend, target: Pane, lossConfirmed: Boolean) {
        val h = herdr ?: return
        val connection = h.connectionIdentity ?: return keepForLink(p.id)
        val server = current?.id
        if (!forceReads.add(p.id)) return
        viewModelScope.launch {
            try {
                val fresh = runCatching { h.readStyledViewport(target.id, connection) }.getOrNull().orEmpty()
                val row = pendingSends.firstOrNull { it.id == p.id && it.removable } ?: return@launch
                if (locked) return@launch sayOnRow(p.id, LOCKED_KEPT)
                val now = pane(target.id)
                if (!hasPendingQuestion(target)) {  // 2.2.20: only the box is read here; an unreadable box leaves the last card to decide
                    if (now == null || !now.sameCardOccupant(target) || herdr !== h || current?.id != server || link != Link.CONNECTED)
                        return@launch sayOnRow(p.id, "Not sent: the pane has another agent now. The message stays here.")
                    return@launch forceSendHeld(row, now, lossConfirmed, fresh.takeIf { it.isNotBlank() })
                }
                if (fresh.isBlank() || now == null || !now.sameCardOccupant(target) || herdr !== h || current?.id != server ||
                    link != Link.CONNECTED || waitingForHermesComposer(now.id) || blocksNormalSend(now, fresh, freshScreen = true))
                    return@launch sayOnRow(p.id, "Not sent: answer ${target.agentName}'s question first. The message stays here.")
                forceSendHeld(row, now, lossConfirmed, fresh)
            } finally { forceReads.remove(p.id) }
        }
    }

    /** [bound] with the app lock checked up to the write itself (2.2.19); a lock keeps the row, never a secret path's. */
    private fun untilLocked(bound: BoundSend): BoundSend = bound.copy(
        admitted = { !locked && bound.admitted?.invoke() != false },
        refusedNote = bound.refusedNote ?: LOCKED_KEPT, keepRow = bound.restoreDraft,
    )

    /** 2.2.20: a Force send that would clear a folded paste (Oh My Pi, Copilot press Ctrl+U first) waits for a tap that names the loss. */
    internal var forceLossConfirm by mutableStateOf<PendingSend?>(null)
        private set
    /** The pane as it was when the question was asked: the confirmation needs the same occupant (2.2.20, review M1). */
    private var forceLossPane: Pane? = null
    internal fun confirmForceLoss() {
        val asked = forceLossConfirm
        val askedPane = forceLossPane
        cancelForceLoss()
        // The question belongs to its chat: from another screen, a tap is not a confirmation.
        if (asked == null || askedPane == null || (screen as? Screen.Agent)?.paneId != askedPane.id) return
        forceSendPending(asked.id, askedPane)
    }
    internal fun cancelForceLoss() { forceLossConfirm = null; forceLossPane = null }

    private fun forceSendHeld(p: PendingSend, target: Pane, lossConfirmed: Boolean = false, fresh: String? = null) {
        val id = p.id
        if (id in typingHeld) return sayOnRow(id, ON_ITS_WAY)
        if (sentOrWriting(id)) return sayOnRow(id, JUST_SENT)
        // Oh My Pi and Copilot press Ctrl+U before the message; with a folded paste in the box that deletes it.
        // The box is read at the tap when it can be (fresh); otherwise the last card state decides.
        if (!lossConfirmed && com.billmongan.herdrdroid.herdr.AgentComposers.clearKey(target.agent) != null &&
            (if (fresh != null) com.billmongan.herdrdroid.herdr.paneDraftOf(fresh, target.agent)?.text
             else paneDraft?.takeIf { it.target.pane.id == target.id }?.text).let { com.billmongan.herdrdroid.herdr.hasPasteLabel(it) }) {
            forceLossConfirm = p
            forceLossPane = target
            return
        }
        val then = heldThen[id] ?: {}
        dismissPending(id)
        // A deliberate force send bypasses the input-line guard, never the app lock.
        sendMessage(target, p.text, force = true, delivered = then, bound = untilLocked(p.bound ?: BoundSend(target, p.text)))
    }

    internal var pendingResend by mutableStateOf<PendingSend?>(null)
        private set

    internal fun askPendingResend(id: Long) {
        val pending = pendingSends.firstOrNull {
            it.id == id && it.canResend && it.serverId == current?.id && it.paneId == (screen as? Screen.Agent)?.paneId
        } ?: return
        resendConfirm = null
        pendingResend = pending
    }

    private fun resendPending(pending: PendingSend) {
        if (sentOrWriting(pending.id)) return sayOnRow(pending.id, JUST_SENT)
        val target = pane(pending.paneId) ?: return
        val client = herdr ?: return
        val connection = client.connectionIdentity ?: return
        if (!pending.canResend || pending !in pendingSends || linkDown ||
            (pending.serverId != current?.id || pending.paneId != (screen as? Screen.Agent)?.paneId) ||
            pending.recipient?.sameCardOccupant(target) != true ||
            target.status == Status.NEEDS_YOU ||
            target.status == Status.WORKING && !takesInputDuringBackgroundWork(target.agent) ||
            hasPendingQuestion(target) || refuseUnconfirmedSend(target.id))
            // 2.2.19: Resend is never grey, so a refusal says so and keeps the message.
            return sayOnRow(pending.id, "Not sent: ${target.agentName} can't take it just now (not connected, working, or a question is open). The message stays here.")
        val then = heldThen[pending.id] ?: pending.onDelivered
        val binding = untilLocked(pending.bound ?: BoundSend(target, pending.text))
        if (binding.connection != null && binding.connection !== connection) return
        dismissPending(pending.id)
        sendOne(target, pending.text, bound = binding.copy(connection = connection), delivered = then,
            retryOf = pending)
    }

    /** For each held send, what to do once it is delivered (see [forceSendPending]). */
    private val heldThen = java.util.concurrent.ConcurrentHashMap<Long, () -> Unit>()

    fun dismissPending(id: Long) {
        val pending = pendingSends.firstOrNull { it.id == id && it.removable } ?: return
        queue.removeAll { it.pendingId == id }
        queuedCount = queue.size
        heldThen.remove(id)
        if (pendingResend?.id == id) pendingResend = null
        pendingSends = pendingSends - pending
        if (lastSentMark == SentMark(pending.serverId, pending.paneId, pending.text) &&
            pendingSends.none { it.isFor(pending.serverId, pending.paneId) && it.text == pending.text }
        ) lastSentMark = null
    }

    // -- The long-press menu on a message that waits here (2.2.20) ------------------------------------

    private val ON_ITS_WAY = "This message is already on its way to the agent, so it can't be changed or removed."

    /** Held sends being typed at this moment, and until their row says so, for every agent: no tap sends or removes them. */
    private val typingHeld = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /**
     * Says [why] on the waiting message's own row, not in a passing note; a message with no row left gets the note, in
     * the pane it was for when [server] and [paneId] name it. The pane's own raw-key panel is armed, never the open
     * pane's: a refusal can arrive after another pane was opened.
     */
    internal fun sayOnRow(id: Long, why: String, server: String? = null, paneId: String? = null) {
        val q = queuedById(id)
        val p = pendingSends.firstOrNull { it.id == id }
        when {
            q != null -> {
                updateQueued(id) { it.copy(note = why) }
                armRefusedPane(q.serverId, q.paneId, why)
            }
            p != null -> {
                pendingSends = pendingSends.map { if (it.id == id) it.copy(said = why) else it }
                armRefusedPane(p.serverId, p.paneId, why)
            }
            paneId != null -> paneFlash(server, paneId, why)
            else -> flash(why)
        }
        if (q != null || p != null) viewModelScope.launch {
            // What a tap could not do is old news after a while; a row that waits for a tap keeps its reason.
            delay(SAID_MS)
            if (queuedById(id)?.let { it.note == why && !it.needsTap && !it.mayHaveSent } == true) updateQueued(id) { it.copy(note = null) }
            if (pendingSends.any { it.id == id && it.said == why }) pendingSends = pendingSends.map { if (it.id == id) it.copy(said = null) else it }
        }
    }

    /** How long a row shows what its last tap could not do, before it shows why it waits now (2.2.20). */
    private val SAID_MS = 30_000L

    private fun armRefusedPane(server: String?, paneId: String, why: String) {
        if (server == current?.id) armRawAnswerIfRefusal(why, paneId)
    }

    /** The note under a greyed message (see [sayOnRow]), or null. */
    internal fun greyedNote(paneId: String, text: String, at: Long): String? =
        pendingSends.firstOrNull { it.isFor(current?.id, paneId) && it.text == text && it.at == at }?.said

    /** Remove on a held message: true when it is gone and was never typed; else its row says why. */
    fun removeHeld(id: Long): Boolean {
        val p = pendingSends.firstOrNull { it.id == id }
        if (p == null || !p.removable || id in typingHeld) {
            sayOnRow(id, ON_ITS_WAY)
            return false
        }
        dismissPending(id)
        // A message that never went is dropped, not given back to the box; one that may have gone still is (2.2.7).
        if (!p.canResend) takeFromFlight(p)
        return true
    }

    /** Edit on a held message: takes it off its row and gives its text for the message box; null when it can't (its row says why). */
    fun editHeld(id: Long): String? {
        val p = pendingSends.firstOrNull { it.id == id }
        val typed = p?.let { draftsInFlight[draftKey(it.serverId.orEmpty(), it.paneId)]?.takeIf { _ -> ownFlight(it) } ?: it.text }
        return if (removeHeld(id)) typed else null
    }

    private fun ownFlight(p: PendingSend): Boolean = draftKey(p.serverId.orEmpty(), p.paneId).let { key ->
        (draftsInFlightWire[key] ?: draftsInFlight[key]) == p.text && pendingSends.none { it.id != p.id && it.isFor(p.serverId, p.paneId) && it.text == p.text }
    }

    private fun takeFromFlight(p: PendingSend) {
        if (!ownFlight(p)) return
        val key = draftKey(p.serverId.orEmpty(), p.paneId)
        draftsInFlight.remove(key)
        draftsInFlightWire.remove(key)
    }

    var pendingSends by mutableStateOf<List<PendingSend>>(emptyList())
        private set

    /**
     * Letters and digits only, lower case, first 60: so spacing or punctuation can't hide a match. A secret's path is
     * kept whole (2.2.20): under a long home folder two of them differ only after that.
     */
    private fun norm(t: String) = t.filter { it.isLetterOrDigit() }.lowercase().let { if (com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(t)) it else it.take(60) }

    /** How many of your messages in the open conversation match [text]. */
    private fun sameTextCount(text: String): Int {
        val want = norm(text)
        // 2.2.17: Hermes logs a typed file path (a Send a secret path) as "[User attached file: <path>]".
        return transcriptItems.count { it is UserItem && norm(com.billmongan.herdrdroid.herdr.hermesTypedTextOf(it.text)) == want }
    }

    /**
     * Every message sent from this phone that the agent's log doesn't show yet, oldest first. An
     * agent that is working takes them in turn, so they stay up to 15 minutes; the screen view
     * (agents without a log) shows only the last for 20 seconds.
     */
    fun pendingFor(paneId: String): List<Pair<String, Long>> {
        val now = System.currentTimeMillis()
        val hasLog = transcriptPane == paneId && transcriptState == TranscriptMode.ON
        return pendingSends.filter { it.isFor(current?.id, paneId) && !it.removable && now - it.at < (if (hasLog) 15 * 60_000L else 20_000L) }
            .map { it.text to it.at }
    }

    /** hd2217-chat-queued: why the oldest held (never typed) send is waiting, or null. */
    fun heldNoteFor(paneId: String): String? {
        val held = pendingSends.filter { it.isFor(current?.id, paneId) && it.waiting && it.held != null }
            .minByOrNull { it.at }
        return held?.held?.let { "Not sent yet: $it" }
    }


    /**
     * Stop: the agent's interrupt keys, once, now (2.2.7: never queued or kept for a reconnect, no screen
     * check). 2.2.15: only another agent on two reads holds it (Stop anyway); a new connection retries once.
     */
    fun stopPane(pane: Pane, anyway: Boolean = false, retried: Boolean = false) {
        if (refuseUnconfirmedSend(pane.id)) return
        val h = herdr
        val connection = h?.connectionIdentity
        if (h == null || connection == null || link != Link.CONNECTED || locked) {
            flash("Not stopped: ${pane.agentName} isn't connected just now.")
            return
        }
        val keys = com.billmongan.herdrdroid.herdr.stopKeys(pane.agent)
        val server = current?.id
        // Codex's review: checked again right before the keys, after the occupant read suspended.
        fun stillHere() = !locked && herdr === h && current?.id == server && link == Link.CONNECTED && h.connectionIdentity === connection
        viewModelScope.launch {
            try {
                // The agent, not its session, folder, tab or terminal ids, which move while it works.
                val seen = if (anyway) null else harnessChanged(pane) { h.relayPane(pane.id, connection) }
                if (seen != null) return@launch SendAnyway.offer(SendAnywayAsk(pane.id,
                    stopOtherAgentTitle(pane.agentName), seen.map(::occupantReading),
                    "Stop anyway", { stopPane(pane, anyway = true) }) { stillHere() })
                if (!stillHere()) {
                    flash("Not stopped: the app locked or the server changed before it went.")
                    return@launch
                }
                h.sendKeys(pane.id, *keys.toTypedArray(), expectedConnection = connection)
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "${pane.id}: stop (${keys.joinToString(" ")})")
                if (herdr === h) readPane(pane.id)
            } catch (c: CancellationException) {
                throw c
            } catch (e: com.billmongan.herdrdroid.ssh.ConnectionChanged) {
                if (!retried) stopPane(pane, anyway, retried = true) else flash("Not stopped: the connection changed. Tap Stop again.")
            } catch (e: LinkDown) {
                flash("Stop may not have reached ${pane.agentName}: the link dropped.")
                if (herdr === h) linkLost(e)
            } catch (e: Exception) {
                flash("Couldn't stop ${pane.agentName}: ${friendly(e)}")
            }
        }
    }

    /**
     * Copies a file picked in the message box to ~/.herdrdroid/inbox on the computer, then hands
     * its path to [done] so the message can point the agent at it.
     */
    /** 2.2.7: a file the computer has, waiting to go into [paneId]'s message box on [serverId] (pre-review L8). */
    data class AttachedPath(val serverId: String, val paneId: String, val path: String)
    var attachedPath by mutableStateOf<AttachedPath?>(null)
        private set
    fun attachedPathTaken(a: AttachedPath) { if (attachedPath == a) attachedPath = null }

    /** The chat's attach: the path goes into [paneId]'s message box when the file is there (see [attachedPath]). */
    fun attach(uri: Uri, paneId: String) {
        val serverId = current?.id ?: return
        attachFile(uri, { attach(uri, paneId) }) { path -> attachedPath = AttachedPath(serverId, paneId, path) }
    }

    /** Hermes's chat and a share into the app: [done] gets the path once the file is there. */
    fun attach(uri: Uri, done: (String) -> Unit) {
        attachFile(uri, { attach(uri, done) }, done)
    }

    private fun attachFile(uri: Uri, retry: () -> Unit, done: (String) -> Unit) {
        if (uploading) return
        val app = getApplication<Application>()
        uploading = true
        attachFailure = null
        act(null, "Couldn't attach the file") { h ->
            var name = "attachment"
            try {
                val (n, bytes) = withContext(Dispatchers.IO) {
                    val n = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: "attachment"
                    val b = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                    n to b
                }
                name = n
                if (bytes.size > 50 * 1024 * 1024) throw IllegalArgumentException("That file is over 50 MB.")
                // 2.2.7: the message points at the file only once the computer has all of it.
                val receipt = h.uploadVerified(name, bytes)
                notice = "Attached $name (${com.billmongan.herdrdroid.herdr.LongText.size(receipt.size)}), " +
                    (if (receipt.sha256.isEmpty()) "its size checked on the computer (it has no checksum tool)." else "checked on the computer.")
                done(receipt.path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attachFailure = AttachFailure(name, com.billmongan.herdrdroid.diag.DiagLog.describe(e), retry)
            } finally {
                uploading = false
            }
        }
    }

    /** 2.2.7: an attachment that didn't arrive whole: shown with Retry; nothing points at it. */
    data class AttachFailure(val name: String, val why: String, internal val retry: () -> Unit)
    var attachFailure by mutableStateOf<AttachFailure?>(null)

    fun retryAttach() {
        val f = attachFailure ?: return
        attachFailure = null
        f.retry()
    }

    // ---- 2.2.7: Send a secret ([com.billmongan.herdrdroid.herdr.SecretDrop]) -------------------
    // A separate path from the attach above (Bill: "I still like the regular file upload"). The
    // secret lives only in the dialog and the one send; never queued for a lost link, never in a
    // draft, a log or the clipboard. 2.2.17: only its path is sent to the chosen pane, as one message.

    var secretBusy by mutableStateOf(false)
        private set

    private fun secretPanes(serverId: String): List<Pane>? = when {
        serverId == current?.id -> panes
        else -> fleetStates[serverId]?.takeIf { st -> st.error == null && st.server == servers.firstOrNull { it.id == serverId } }?.panes
    }

    /** 2.2.7 (Codex's review): with the connection current when the dialog listed it. */
    private fun secretTarget(s: Server, p: Pane, connection: Any?) =
        SecretTarget(s.id, p.id, s.label, com.billmongan.herdrdroid.ui.sessionName(p), p, connection)

    /** Every pane a secret can go to: the open server's first, then each other connected server's. */
    fun secretTargets(): List<SecretTarget> {
        val cur = current ?: return emptyList()
        val conn = herdr?.connectionIdentity
        val here = if (link == Link.CONNECTED && conn != null) panes.map { secretTarget(cur, it, conn) } else emptyList()
        val others = servers.filter { it.id != cur.id && fleet?.herdr(it.id)?.connectionIdentity != null }
            .flatMap { s -> val c = fleet?.herdr(s.id)?.connectionIdentity; secretPanes(s.id).orEmpty().map { secretTarget(s, it, c) } }
        return here + others + hermesSecretTargets(cur, conn)
    }

    /**
     * 2.2.13: Hermes (Telegram) conversations as Send a secret destinations, newest first. Only on
     * the open server, whose Hermes gateway the chat already reaches; empty (with [secretHermesNote]
     * saying why) when there is no Hermes pane, it is offline or it lists nothing.
     */
    private fun hermesSecretTargets(cur: Server, conn: Any?): List<SecretTarget> {
        val chat = secretHermesChat() ?: return emptyList()
        if (chat.phase == com.billmongan.herdrdroid.hermes.HermesPhase.OFFLINE || conn == null) return emptyList()
        val now = System.currentTimeMillis() / 1000.0
        return chat.sessions.sortedByDescending { it.lastActive }.take(30).map { s ->
            SecretTarget(
                cur.id, "hermes:" + s.id, cur.label,
                com.billmongan.herdrdroid.herdr.hermesSessionLine(s.title, s.preview, hermesSessionSourceLabel(s.source), s.lastActive, now),
                null, conn, hermesId = s.id, hermesGateway = chat.gatewayConnection,
            )
        }
    }

    /** The Hermes chat for the secret dialog: only when the open server has a Hermes pane and is connected. */
    private fun secretHermesChat(): HermesChat? {
        if (link != Link.CONNECTED || hermesPaneId() == null) return null
        return hermesChat()?.also { if (it.phase != com.billmongan.herdrdroid.hermes.HermesPhase.OFFLINE) it.refreshSessions() }
    }

    /** 2.2.13: why "Hermes (Telegram)" is not in the Agent list, or null when it is (or will be once it loads). */
    fun secretHermesNote(): String? {
        if (link != Link.CONNECTED) return "Hermes (Telegram) is unavailable: not connected."
        if (hermesPaneId() == null) return "Hermes (Telegram) is unavailable: no Hermes on this server."
        val chat = existingHermesChat() ?: return "Hermes (Telegram) is connecting."
        return when {
            chat.phase == com.billmongan.herdrdroid.hermes.HermesPhase.OFFLINE -> "Hermes (Telegram) is unavailable: its gateway is offline."
            chat.sessions.isEmpty() && chat.loadingSessions -> "Hermes (Telegram) is loading its conversations."
            chat.sessions.isEmpty() -> "Hermes (Telegram) has no conversations to send to."
            else -> null
        }
    }

    /** The open server's Hermes chat when [t] (a Hermes conversation) is still listed on the gateway connection it was chosen from. */
    private fun hermesStillTheChoice(t: SecretTarget): HermesChat? {
        val chat = existingHermesChat() ?: return null
        val id = t.hermesId ?: return null
        return chat.takeIf {
            t.serverId == current?.id && it.phase != com.billmongan.herdrdroid.hermes.HermesPhase.OFFLINE &&
                t.hermesGateway != null && it.gatewayConnection === t.hermesGateway && it.sessions.any { s -> s.id == id }
        }
    }

    internal val secretSender = com.billmongan.herdrdroid.herdr.SecretSender(object : com.billmongan.herdrdroid.herdr.SecretSender.Port {
        override fun present(t: SecretTarget) = secretPanes(t.serverId)?.any { t.matches(it) } == true
        override fun bind(serverId: String): com.billmongan.herdrdroid.herdr.SecretSender.Bound? {
            val h = when {
                locked -> null
                serverId == current?.id -> herdr?.takeIf { link == Link.CONNECTED }
                else -> fleet?.herdr(serverId)?.takeIf { secretPanes(serverId) != null }
            } ?: return null
            val connection = h.connectionIdentity ?: return null
            return com.billmongan.herdrdroid.herdr.SecretSender.Bound(
                h.secretRunOn(connection), { id -> h.relayPane(id, connection) }, h::beginSecretSend, h::endSecretSend, connection,
            )
        }
        override suspend fun sendPath(t: SecretTarget, path: String): com.billmongan.herdrdroid.herdr.SecretPathResult {
            // 2.2.17: the app's own guarded send (screen read, held while the box is busy, occupant-bound
            // write, typed with Enter, lost-Enter watch), only to the same occupant on the open server and
            // pinned connection. Never put back into a message box.
            if (t.serverId != current?.id || link != Link.CONNECTED) return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused()
            val client = herdr ?: return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused()
            if (client.backend == Backend.CORE) {
                return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused("herdr-core cannot verify the pane occupant before sending")
            }
            val conn = t.connection ?: client.connectionIdentity
            if (t.connection != null && client.connectionIdentity !== t.connection) {
                return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused()
            }
            val p = pane(t.paneId)?.takeIf { t.matches(it) } ?: return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused()
            if (hermesUnconfirmed(p.id)) {
                return com.billmongan.herdrdroid.herdr.SecretPathResult.Refused("Hermes is still switching sessions")
            }
            val outcome = kotlinx.coroutines.CompletableDeferred<com.billmongan.herdrdroid.herdr.SecretPathResult>()
            val message = com.billmongan.herdrdroid.herdr.SecretDrop.pathMessage(p.agent, path)
            val bound = BoundSend(
                occupant = p,
                text = message,
                restoreDraft = false,
                connection = conn,
                onDropped = { why ->
                    if (!outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Refused(why))) {
                        finishSecret(com.billmongan.herdrdroid.herdr.SecretOutcome.Saved(t, path, sent = false, detail = why))
                    }
                },
                onUncertain = {
                    if (!outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Uncertain)) {
                        finishSecret(com.billmongan.herdrdroid.herdr.SecretOutcome.Saved(t, path, sent = false, uncertain = true))
                    }
                },
            )
            var pendingId: Long? = null
            val job = sendOne(
                p, message,
                bound = bound,
                delivered = {
                    if (!outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Sent)) {
                        finishSecret(com.billmongan.herdrdroid.herdr.SecretOutcome.Saved(t, path, sent = true))
                    }
                },
                onHeld = { outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Held) },
                onPendingId = { pendingId = it },
            )
            if (job == null) {
                pendingId?.let(::dismissPending)
                outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Refused())
            } else {
                job.invokeOnCompletion {
                    if (outcome.complete(com.billmongan.herdrdroid.herdr.SecretPathResult.Refused())) {
                        pendingId?.let { id ->
                            if (pendingSends.any { it.id == id && it.awaitingLink }) dismissPending(id)
                        }
                    }
                }
            }
            return outcome.await()
        }
        override fun hermesPresent(t: SecretTarget) = hermesStillTheChoice(t) != null
        override suspend fun sendHermes(t: SecretTarget, text: String): com.billmongan.herdrdroid.herdr.HermesSent {
            // 2.2.13: bound to the conversation id and gateway captured with the choice; the delivery has its own
            // attachment and leaves the app's open Hermes chat exactly as it was.
            val chat = hermesStillTheChoice(t) ?: return com.billmongan.herdrdroid.herdr.HermesSent(false, "that conversation is no longer the one you chose")
            val r = chat.deliverTo(t.hermesId!!, t.hermesGateway ?: return com.billmongan.herdrdroid.herdr.HermesSent(false, "Hermes is not connected"), text)
            return com.billmongan.herdrdroid.herdr.HermesSent(r.delivered, r.why ?: r.state.name.lowercase())
        }
    })

    private fun finishSecret(o: com.billmongan.herdrdroid.herdr.SecretOutcome) {
        val text = com.billmongan.herdrdroid.herdr.secretNotice(o)
        notice = text
    }

    /**
     * Typed text: [bytes] are zeroed once sent or refused. False, and nothing taken, while another
     * secret is still being saved (omp's audit: it was dropped silently); the dialog stays open and says so.
     */
    fun sendSecret(target: SecretTarget, label: String?, bytes: ByteArray): Boolean {
        if (secretBusy) { bytes.fill(0); return false }
        secretBusy = true
        viewModelScope.launch {
            try { finishSecret(secretSender.send(target, label, true, bytes)) } finally { secretBusy = false }
        }
        return true
    }

    /** A picked file: read here (up to the limit), sent, and zeroed; named by [label] or its own name. */
    fun sendSecretFile(target: SecretTarget, label: String?, uri: Uri): Boolean {
        if (secretBusy) return false
        secretBusy = true
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val read = withContext(Dispatchers.IO) {
                    runCatching {
                        val n = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                        val max = com.billmongan.herdrdroid.herdr.SecretDrop.MAX_BYTES
                        val b = app.contentResolver.openInputStream(uri)?.use { input ->
                            com.billmongan.herdrdroid.herdr.SecretDrop.readBounded(input, max)
                        } ?: ByteArray(0)
                        n to b
                    }
                }
                val (name, bytes) = read.getOrElse { finishSecret(com.billmongan.herdrdroid.herdr.SecretOutcome.Refused("Couldn't read that file, so nothing was saved.")); return@launch }
                finishSecret(secretSender.send(target, label?.takeIf { it.isNotBlank() } ?: name, false, bytes))
            } finally { secretBusy = false }
        }
        return true
    }

    // ---- Attachments ----------------------------------------------------------------------------

    /** Recently fetched attachments, up to 32 MB, so scrolling back doesn't fetch them again. */
    private val attachmentCache = object : android.util.LruCache<String, ByteArray>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    /** An attachment's bytes, from the agent's log, OpenCode's blob table, or a file on the computer. */
    suspend fun attachmentBytes(item: com.billmongan.herdrdroid.transcript.ImageItem): Result<ByteArray> {
        val cacheKey = item.path?.let { "file:$it" } ?: item.key
        attachmentCache.get(cacheKey)?.let { return Result.success(it) }
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching {
            when {
                item.logFile != null -> h.logImage(item.logFile, item.logOffset, item.logIndex ?: "[]", transcriptScript)
                item.blobDb != null && item.blobHash != null -> h.blob(item.blobDb, item.blobHash, transcriptScript)
                item.path != null -> h.fetchFile(item.path)
                else -> throw IllegalStateException("Nothing to fetch.")
            }
        }.onSuccess { attachmentCache.put(cacheKey, it) }
    }

    // ---- Hermes through its gateway ------------------------------------------------------------

    // Keep one snapshot so the aggregate wait and its attribution cannot get out of sync.
    private var hermesLiveStates by mutableStateOf<List<HermesLiveState>>(emptyList())
    private val hermesState: Status? get() =
        com.billmongan.herdrdroid.hermes.hermesLiveRollupStatus(hermesLiveStates, hermes?.externalPromptSnapshotSession?.id)
    private var hermesPoll: Job? = null

    private fun pollHermes() {
        if (hermesPoll?.isActive == true) return
        hermesPoll = viewModelScope.launch {
            while (isActive) {
                val before = hermesState
                // 2.2.12 crash fix: one failed round is logged and the loop goes on; nothing leaves this job.
                try {
                    refreshHermesGatewayPrompts()
                    readHermesPrompts()
                    checkTimedDefaults()
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("hermes", "prompt round failed (${e.javaClass.simpleName})")
                }
                if (!isActive) return@launch // Do not restore a closed server's snapshot after cancellation.
                val states = hermesLiveStates
                val next = hermesState
                if (next != before) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("hermes", "conversations: " +
                        states.joinToString { it.status }.ifBlank { "gateway not answering" } + " -> ${next ?: "pane status"}")
                }
                delay(15_000)
            }
        }
    }

    /**
     * 2.2.12 (Bill, 2026-11-28: a Telegram conversation's approval showed nowhere in the app): the prompts
     * Hermes's messaging conversations wait on, read with every gateway poll while one of them waits
     * ([com.billmongan.herdrdroid.hermes.readGatewayPrompts]). The Hermes pane's chat and terminal views
     * show each as its own card; the pane itself stays as herdr and its screen say (2.1.5).
     */
    internal var hermesGatewayPrompts by mutableStateOf<List<com.billmongan.herdrdroid.hermes.GatewayPrompt>>(emptyList())
        private set
    internal val additionalGatewayPrompts: List<com.billmongan.herdrdroid.hermes.GatewayPrompt>
        get() = hermesGatewayPrompts.filter { prompt ->
            prompt.sessionId != hermes?.externalPromptSnapshotSession?.id && hermesPromptCards.none {
                it.key.sessionId == prompt.sessionId && it.key.promptId == prompt.promptId
            }
        }
    /** The prompt id whose answer is on its way, so its card can't be tapped twice. */
    internal var hermesGatewayAnswering by mutableStateOf<String?>(null)
        private set
    private var hermesGatewayAnswerAttempt: Any? = null

    private var hermesGatewayObserver: HermesGatewayPromptObserver? = null
    private var hermesGatewayObserverConnection: Any? = null

    private fun stopHermesGatewayObserver() {
        hermesGatewayObserver?.close()
        hermesGatewayObserver = null
        hermesGatewayObserverConnection = null
        hermesLiveStates = emptyList()
        hermesGatewayPrompts = emptyList()
    }

    private suspend fun refreshHermesGatewayPrompts() {
        val socket = ssh
        val connection = socket?.connectionIdentity
        if (socket == null || connection == null || !foreground || locked || herdr == null ||
            link != Link.CONNECTED || panes.none { !it.isProbe && it.agent.equals("hermes", true) }) {
            stopHermesGatewayObserver()
            return
        }
        val observer = hermesGatewayObserver?.takeIf { hermesGatewayObserverConnection === connection }
            ?: run {
                stopHermesGatewayObserver()
                HermesGatewayPromptObserver(HermesGateway.observer(socket)).also {
                    hermesGatewayObserver = it
                    hermesGatewayObserverConnection = connection
                }
            }
        val read = observer.read()
        if (observer !== hermesGatewayObserver || socket !== ssh || socket.connectionIdentity !== connection ||
            !foreground || locked || link != Link.CONNECTED) return
        hermesLiveStates = read?.states.orEmpty()
        val next = read?.prompts.orEmpty()
        if (next != hermesGatewayPrompts) {
            com.billmongan.herdrdroid.diag.DiagLog.log("hermes", "messaging prompts: ${next.size} (" +
                next.joinToString { "${it.kind} from ${it.sourceLabel}" } + ")")
            hermesGatewayPrompts = next
        }
    }

    /**
     * 2.2.12: answers a messaging conversation's prompt from its card. "session" and "always" go only with
     * their phrase typed in [confirmed]; the answer re-proves the prompt and the herdr-bridge mark first.
     */
    internal fun answerHermesGatewayPrompt(p: com.billmongan.herdrdroid.hermes.GatewayPrompt, choice: String,
        answer: String? = null, confirmed: String? = null) {
        if (hermesGatewayAnswerAttempt != null) return
        val socket = ssh
        val connection = socket?.connectionIdentity
        val server = current?.id
        if (!foreground || locked || link != Link.CONNECTED || socket == null || connection == null || server == null ||
            p !in hermesGatewayPrompts) {
            flash("Not sent. The Hermes question or its connection is no longer current.")
            return
        }
        val attempt = Any()
        hermesGatewayAnswerAttempt = attempt
        hermesGatewayAnswering = p.promptId
        fun sameConnection() = foreground && !locked && link == Link.CONNECTED &&
            current?.id == server && ssh === socket && socket.connectionIdentity === connection
        viewModelScope.launch {
            val outcome = try {
                answerGatewayPromptFromCard(HermesGateway.observer(socket), p, choice, answer, confirmed) {
                    hermesGatewayAnswerAttempt === attempt && sameConnection()
                }
            } finally {
                if (hermesGatewayAnswerAttempt === attempt) {
                    hermesGatewayAnswerAttempt = null
                    hermesGatewayAnswering = null
                }
            }
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "Hermes ${p.sourceLabel} ${p.kind}: ${outcome.name.lowercase()}")
            if (sameConnection()) {
                flash(outcome.note)
                refreshHermesGatewayPrompts()
            }
        }
    }

    /** The native Hermes chat for this server, made and connected on first use. */
    internal fun existingHermesChat(): HermesChat? = hermes

    fun hermesChat(externalFirst: Boolean = false): HermesChat? {
        hermes?.let { return it }
        val s = ssh ?: return null
        return HermesChat(s, viewModelScope, externalFirst || pendingHermesOpen != null).also { chat ->
            hermes = chat
            // 2.2.12: the attached conversation's prompts reach the Questions view, the alerts and the activity list.
            chat.onNativePromptActivity = { if (hermes === chat) refreshHermesPromptCards() }
            chat.onNativePromptAnswered = { prompt, action -> if (hermes === chat) recordHermesPromptAnswer(chat, prompt, action) }
            chat.start()
        }
    }

    // ---- Hermes messaging prompts from any screen (2.2.12) --------------------------------------

    /** Waiting Hermes messaging prompts (Telegram approvals and questions) on the open server. */
    internal var hermesPromptCards by mutableStateOf<List<HermesPromptCard>>(emptyList())
        private set
    /** Hermes prompts answered from this phone, newest first. The response text is never kept. */
    internal var hermesPromptActivity by mutableStateOf<List<HermesPromptActivity>>(emptyList())
        private set
    /** A conversation for the Hermes pane's live chat to open, taken by that screen. */
    internal var pendingHermesOpen by mutableStateOf<HermesSession?>(null)
    private var hermesQuestionWatch: HermesQuestionWatch? = null
    private var hermesFeedPrompts = emptyList<GatewayPrompt>()
    private val hermesPromptAlerted = linkedMapOf<String, String>()
    private val hermesPromptOpenTokens = HermesPromptOpenTokens()
    private var pendingHermesPromptOpenKey: String? = null
    private var openingHermesPrompt: Job? = null
    private var hermesFeedRetryAt = 0L
    private var hermesFeedFailures = 0
    private var hermesPromptLoadingNotice: String? = null

    /**
     * Reads the summaries of every waiting messaging prompt except the attached conversation's, on a
     * read-only gateway socket of its own. Only on a server with a Hermes pane, and only while the
     * app is in front or alerts are on. A failed read keeps the last list and waits longer each time.
     */
    internal suspend fun readHermesPrompts() {
        val s = ssh
        if (hermesPaneId() == null || s == null || herdr == null) {
            stopHermesPromptWatch()
            hermesFeedPrompts = emptyList()
            hermesLiveStates = emptyList()
            refreshHermesPromptCards()
            return
        }
        if (locked || (!foreground && (!watching || current?.overWebSocket == true))) {
            stopHermesPromptWatch()
            return
        }
        if (System.currentTimeMillis() < hermesFeedRetryAt) return
        val watch = hermesPromptWatch(s)
        val read = watch.readState(setOfNotNull(hermes?.externalPromptSnapshotSession?.id))
        if (hermesQuestionWatch !== watch || ssh !== s) return
        if (read == null) {
            hermesLiveStates = emptyList()
            hermesFeedFailures = (hermesFeedFailures + 1).coerceAtMost(10)
            hermesFeedRetryAt = System.currentTimeMillis() + 30_000L * hermesFeedFailures
            return
        }
        hermesFeedFailures = 0
        hermesFeedRetryAt = 0L
        hermesFeedPrompts = read.prompts
        hermesLiveStates = if (foreground) read.states else emptyList()
        refreshHermesPromptCards()
    }

    private fun hermesPromptWatch(link: HerdrSsh): HermesQuestionWatch =
        hermesQuestionWatch ?: HermesQuestionWatch(HermesGateway.observer(link)).also { hermesQuestionWatch = it }

    private fun stopHermesPromptWatch() {
        hermesQuestionWatch?.close()
        hermesQuestionWatch = null
    }

    private fun clearHermesPromptNotifications() {
        hermesPromptAlerted.values.forEach { Notify.clearHermesPrompt(getApplication<Application>(), it) }
        hermesPromptAlerted.clear()
    }

    private fun refreshHermesPromptCards() {
        val serverId = current?.id
        if (serverId == null) {
            hermesPromptCards = emptyList()
            alertHermesPrompts()
            return
        }
        val chat = hermes
        val snapshot = chat?.externalPromptSnapshotSession
        if (snapshot != null) {
            hermesFeedPrompts = hermesFeedPrompts.filterNot { it.key.sessionId == snapshot.id }
            if (notice == hermesPromptLoadingNotice) notice = null
            hermesPromptLoadingNotice = null
        }
        hermesPromptCards = mergeHermesPromptCards(serverId, hermesFeedPrompts, snapshot,
            chat?.externalPrompts.orEmpty(), hermesPromptCards, System.currentTimeMillis())
        alertHermesPrompts()
    }

    /** One alert per waiting prompt, with no answer buttons: tapping it opens the conversation's prompt in the app. */
    private fun alertHermesPrompts() = guardAlertJob("hermes prompt alerts") { publishHermesPromptAlerts() }

    /**
     * 2.2.12 crash fix: alert publication is best-effort. A failure (a notification that cannot be built or
     * posted, a bad card) is logged and the caller's job goes on; nothing leaves it to reach the app's scope.
     */
    internal fun guardAlertJob(what: String, publish: () -> Unit) {
        try {
            publish()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            com.billmongan.herdrdroid.diag.DiagLog.log("alert", "$what failed (${e.javaClass.simpleName})")
        }
    }

    private fun publishHermesPromptAlerts() {
        val app = getApplication<Application>()
        val pane = hermesPaneId()
        fun inPane(card: HermesPromptCard) = card.native != null && pane != null && paneOnScreen(card.serverId, pane)
        val plan = hermesPromptAlerts(hermesPromptAlerted.keys, hermesPromptCards) { card ->
            watching && !inPane(card) && !(foreground && screen == Screen.Questions)
        }
        // 2.2.20: a prompt whose pane is open now needs no alert beside it; leaving the pane posts it again.
        (plan.gone + hermesPromptCards.filter(::inPane).map { it.id }).forEach { cardId ->
            hermesPromptAlerted.remove(cardId)?.let { openKey ->
                hermesPromptOpenTokens.forget(openKey)
                Notify.clearHermesPrompt(app, openKey)
            }
        }
        if (current == null) return
        for (card in plan.added) {
            val openKey = hermesPromptOpenTokens.issue(card)
            if (Notify.hermesPrompt(app, openKey, card.summary)) hermesPromptAlerted[card.id] = openKey
            else hermesPromptOpenTokens.forget(openKey)
        }
    }

    private fun recordHermesPromptAnswer(chat: HermesChat, prompt: HermesNativePrompt, action: String) {
        val source = hermesPromptCards.firstOrNull {
            it.key.sessionId == prompt.target.sessionId && it.key.promptId == prompt.target.promptId
        }?.sourceLabel ?: chat.externalSession?.takeIf { it.id == prompt.target.sessionId }?.let { hermesSessionSourceLabel(it.source) }
            ?: "Hermes"
        val row = HermesPromptActivity(System.currentTimeMillis(), source, prompt.kind == HermesNativePromptKind.APPROVAL, action)
        hermesPromptActivity = (listOf(row) + hermesPromptActivity).take(HERMES_PROMPT_ACTIVITY_MAX)
        com.billmongan.herdrdroid.diag.DiagLog.log("hermes", row.text)
    }

    private fun hermesPaneId(): String? = panes.firstOrNull { it.agent?.lowercase() == "hermes" && !it.isProbe }?.id

    /**
     * Attaches the app's Hermes chat to [card]'s conversation, so the Questions view shows the whole
     * prompt with the chat's own answer controls (the bridge check, mark tokens and confirm dialogs).
     */
    internal fun loadHermesPrompt(card: HermesPromptCard) {
        if (card.serverId != current?.id || !card.session.readOnly()) return
        val chat = hermesChat(externalFirst = true)
        val loading = if (chat == null) "Hermes is offline. Reconnect to load this question."
            else chat.showExternalQuestion(card.session)
        if (loading != null) {
            hermesPromptLoadingNotice = loading
            notice = loading
        }
    }

    /** Shows [session] in the Hermes pane's live chat, or in the Questions view when no Hermes pane is open here. */
    internal fun openHermesConversation(session: HermesSession) {
        // Only a messaging conversation: a local one would be resumed as this phone's own chat.
        if (!session.readOnly()) return
        val pane = hermesPaneId()
        if (pane == null) {
            hermesChat(externalFirst = true)?.let { if (it.externalSession?.id != session.id) it.open(session) }
            drawerOpen = false
            screen = Screen.Questions
            return
        }
        pendingHermesOpen = session
        drawerOpen = false
        openPane(pane, "hermes-prompt")
    }

    private fun resumePendingHermesPrompt() {
        if (locked || !foreground) return
        pendingHermesPromptOpenKey?.let {
            pendingHermesPromptOpenKey = null
            openHermesPromptFromNotification(it)
        }
    }

    /** Resolve only a privately issued, one-use route and reread its exact pending prompt. */
    fun openHermesPromptFromNotification(openKey: String) {
        if (locked || !foreground) {
            if (hermesPromptOpenTokens.recognized(openKey)) pendingHermesPromptOpenKey = openKey
            return
        }
        openingHermesPrompt?.cancel()
        val target = hermesPromptOpenTokens.take(openKey)
        if (target == null) {
            showUnavailableHermesPrompt()
            return
        }
        openingHermesPrompt = viewModelScope.launch {
            if (target.serverId != current?.id) {
                switchTo(target.serverId, null)
                connectJob?.join()
            }
            if (current?.id != target.serverId) {
                showUnavailableHermesPrompt()
                return@launch
            }
            val visit = screen
            val connected = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                while (link != Link.CONNECTED && current?.id == target.serverId && screen == visit) delay(100)
                ssh?.takeIf { link == Link.CONNECTED && current?.id == target.serverId }
            }
            fun stillHere() = foreground && !locked && screen == visit && current?.id == target.serverId
            if (!stillHere()) return@launch
            if (connected == null) {
                showUnavailableHermesPrompt()
                return@launch
            }
            val identity = connected.connectionIdentity
            val watch = hermesPromptWatch(connected)
            val currentPrompt = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                watch.contains(target.session, target.key)
            } == true
            if (!stillHere()) return@launch
            if (currentPrompt && identity != null && connected.connectionIdentity === identity &&
                ssh === connected && hermesQuestionWatch === watch && link == Link.CONNECTED) {
                openHermesConversation(target.session)
            } else showUnavailableHermesPrompt()
        }
    }

    private fun showUnavailableHermesPrompt() {
        drawerOpen = false
        screen = Screen.Questions
        notice = "That Hermes question is no longer available. Refresh Questions to see what is waiting."
    }

    fun pane(id: String): Pane? = panes.firstOrNull { it.id == id }

    /**
     * 2.2.7: the label an open pane not yet in [panes] had in an earlier tab list of this server
     * (the watcher's, or the last list kept for it), for the title bar's fallback; null when none.
     */
    internal fun paneLabelGuess(id: String): String? {
        val sid = current?.id ?: return null
        val p = (fleetStates[sid]?.panes.orEmpty() + serverPanes[sid].orEmpty()).firstOrNull { it.id == id } ?: return null
        return if (p.agent != null) com.billmongan.herdrdroid.ui.sessionName(p) else p.tabLabel.trim().ifBlank { null }
    }

    /** The open computer's agent versions (1.4.0): agent kind to version. */
    var agentVersions by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** The version of the agent in [paneId], when known. */
    /** The agent's version for a card on [serverId]: known only for the open server (a Questions read of another's is unversioned). */
    internal fun versionFor(serverId: String, agent: String?): String? =
        if (serverId != current?.id) null else com.billmongan.herdrdroid.herdr.ruleAgent(agent)?.let { agentVersions[it] }

    fun versionOf(paneId: String): String? = com.billmongan.herdrdroid.herdr.ruleAgent(pane(paneId)?.agent)?.let { agentVersions[it] }

    /** A short message the screens show once (1.4.0: the debug bundle was copied). */
    var notice by mutableStateOf<String?>(null)

    /**
     * One pane's state as text for a bug report (1.4.0): the app version, the agent, its status and
     * scroll offset, the parser's decision on the last screen (question, choices, highlight, and
     * the fallback card), the chat's cursor and mode, the question records, the last lines of the
     * diagnostic log about this pane, and the last screen. Secrets are taken out by [Redact]. It
     * goes only to this phone's clipboard or share sheet; nothing is written on the computer.
     */
    fun debugBundle(paneId: String): String {
        val p = pane(paneId)
        val screenText = if (paneTextPane == paneId) paneText else ""
        val prompt = com.billmongan.herdrdroid.herdr.detectPrompt(screenText, p?.status == Status.NEEDS_YOU, p?.agent, versionOf(paneId))
        // 2.2.6: the link's own lines too (opaque tags and numbers only), for a stalling connection.
        // The two sets are disjoint, so no line shows twice (a short pane id can match a link line's digits).
        val logLines = com.billmongan.herdrdroid.diag.DiagLog.text().lines()
        val diag = logLines.filter { it.contains(paneId) && !it.contains(" [link] ") }.takeLast(40) +
            logLines.filter { it.contains(" [link] ") }.takeLast(40)
        val raw = buildString {
            appendLine("HerdrDroid ${com.billmongan.herdrdroid.BuildConfig.VERSION_NAME} debug bundle, pane $paneId")
            appendLine("agent: ${p?.agent ?: "none"} (${p?.agentName ?: "?"}) version ${versionOf(paneId) ?: "unknown"}, status ${p?.status}, focused ${p?.focused}, scroll offset ${p?.scrollOffset}")
            appendLine("backend: ${herdr?.backend}, link: $link")
            appendLine()
            appendLine("## Parser decision on the last screen")
            if (prompt == null) appendLine("no question card")
            else {
                appendLine("question: ${prompt.question}")
                appendLine("choices: " + prompt.choices.joinToString(" | ") { "${it.keys}=${it.label}" })
                appendLine("highlighted: ${prompt.selected}, multi-select: ${prompt.multi}, esc rejects: ${prompt.escRejects}, fallback card: ${prompt.region != null}")
                prompt.parts?.let { appendLine("layout: steps ${it.tabs.map { t -> t.title }}, heading ${it.heading}, command ${it.command}") }
            }
            appendLine("last prompt signature: ${lastPromptSig[ck(paneId)]}")
            appendLine()
            appendLine("## Chat")
            appendLine("mode ${transcriptState}, open pane ${transcriptPane}, items ${if (transcriptPane == paneId) transcriptItems.size else transcriptCache[ck(paneId)]?.items?.size}")
            appendLine("cursor: ${if (transcriptPane == paneId) transcriptCursor else transcriptCache[ck(paneId)]?.cursor}")
            appendLine("questions: " + questionsFor(paneId).joinToString("; ") { com.billmongan.herdrdroid.transcript.QuestionLog.label(it) })
            appendLine()
            appendLine("## Diagnostic log (this pane)")
            diag.forEach { appendLine(it) }
            appendLine()
            appendLine("## Last screen")
            appendLine(screenText.lines().takeLast(60).joinToString("\n"))
        }
        return com.billmongan.herdrdroid.diag.Redact.text(raw)
    }

    /**
     * 2.2.7: Export pane screen, read fresh after the tap (see diag/PaneScreenExport.kt). Builds the
     * file's text only; sharing it is a second tap in the dialog. Null without a connected client.
     */
    internal suspend fun paneScreenExport(paneId: String): com.billmongan.herdrdroid.diag.PaneScreenExport? {
        val h = herdr ?: return null
        val p = pane(paneId)
        val (plain, ansi) = h.exportScreens(paneId)
        val prompt = com.billmongan.herdrdroid.herdr.detectPrompt(
            com.billmongan.herdrdroid.herdr.forPhone(ansi), p?.status == Status.NEEDS_YOU, p?.agent, versionOf(paneId))
        return com.billmongan.herdrdroid.diag.PaneScreenExports.build(
            com.billmongan.herdrdroid.BuildConfig.VERSION_NAME, current?.label.orEmpty(), paneId, p, versionOf(paneId),
            plain, ansi, prompt, System.currentTimeMillis())
    }

    /** When each open pane's input line last held typing (1.4.0, the send guard). */
    private val typedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Notes the input line of a pane's screen as just read: any typing in it is remembered for 4 s. */
    internal fun noteInputLineForPaneRead(paneId: String, screen: String) = noteInputLine(paneId, screen)

    private fun noteInputLine(paneId: String, screen: String) {
        val now = com.billmongan.herdrdroid.herdr.inputLineOf(screen, pane(paneId)?.agent) ?: return
        // Typing is the line changing (1.4.6): text that stays the same from one read to the next
        // (a placeholder the plain read can't tell from typing, such as one of Codex's rotating
        // suggestions) is not someone typing. Text that is there is still held by [holdReason].
        // Kept apart from the line's text (from a review: an empty read cleared the 4-second guard at once).
        // Styled and plain reads are compared only with their own kind, since a placeholder reads as ""
        // in one and as text in the other.
        val styled = screen.contains('\u001B')
        // Keyed by server and pane (2.1.1): typing in one server's pane never holds another's.
        val key = ck(paneId)
        val before = lastInputLine.put(if (styled) "$key|styled" else key, now)
        if (styled) styledAt[key] = System.currentTimeMillis()
        // A plain change while the last styled read (within 2.5 minutes) found the line empty is a
        // placeholder changing (Codex rotates its suggestions), not typing (from Grok's review).
        val styledEmpty = !styled && lastInputLine["$key|styled"] == "" &&
            System.currentTimeMillis() - (styledAt[key] ?: 0L) < 150_000L
        if (now.isNotEmpty() && before != null && before != now && !styledEmpty) typedAt[key] = System.currentTimeMillis()
    }

    /** When each pane was last read with its styles (1.4.6). */
    private val styledAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Each pane's input line at the last read, to tell typing (a change) from text that stays (1.4.6). */
    private val lastInputLine = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Why a message must not be typed into [paneId] now (1.4.0, "never type into a busy pane"): text
     * already in its input line at the computer, or someone typing there in the last 4 seconds.
     * Null to send. A pane waiting on a question is answered, not typed into, so it is never held.
     */
    // 2.2.7: a message goes as the agent's prompt, which on Oh My Pi and Copilot clears the box with
    // their own Ctrl+U first ([Herdr.sendMessage]), so a blank box there is empty for it, as for a menu write.
    internal fun holdReasonForPaneRead(paneId: String, screen: String): String? = holdReason(paneId, screen)

    private fun holdReason(paneId: String, screen: String): String? = holdReasonFor(paneId, screen, menuWrite = true)

    /** [holdReason], for a menu write when [menuWrite] (2.2.2: a blank Oh My Pi or Copilot box counts as empty there). */
    private fun holdReasonFor(paneId: String, screen: String, menuWrite: Boolean): String? {
        // The agent's own hint in an empty line ("Press up to edit queued messages") is not typing (1.4.4).
        val agent = pane(paneId)?.agent
        // A draft of several lines can hide the one-row input line (2.1.0): it is still typing.
        val now = com.billmongan.herdrdroid.herdr.inputLineOf(screen, agent, menuWrite)
            ?: return (com.billmongan.herdrdroid.herdr.composerDraftOf(screen, agent) ?: com.billmongan.herdrdroid.herdr.shellModeDraft(screen, agent))?.let { DRAFT_HOLD }
        // The row taken for the input line is the highlighted option of a menu (Kiro's unnumbered
        // approval card, "❯ Yes, single permission"): a question, not text typed at the computer.
        // Still not typed into, but said as it is (1.4.1, from a code review).
        if (now.isNotEmpty() && com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(com.billmongan.herdrdroid.herdr.forPhone(screen))?.choices?.any { it.label.trim() == now } == true)
            return "a question is open in it (\"${now.take(40)}\"); answer it first"
        if (now.isNotEmpty()) return DRAFT_HOLD
        // Rows typed under an empty first row (2.1.0), as the voice and relay sends judge it.
        if (com.billmongan.herdrdroid.herdr.composerDraftOf(screen, agent) != null) return DRAFT_HOLD
        val at = typedAt[ck(paneId)]
        if (at != null && System.currentTimeMillis() - at < 4_000) return "someone was typing in it a moment ago"
        return null
    }

    /** Why a send waits for a draft at the computer (2.1.0): the chat's draft card shows it, with Send draft and Clear draft. */
    private val DRAFT_HOLD = "a draft is typed in its input box at the computer (the chat's Draft in the pane card can send or clear it)"

    internal fun isPaneDraftHold(note: String?): Boolean = note?.contains(DRAFT_HOLD) == true

    /**
     * [failed] (2.2.7, Send now on a queued message): when set, a send that a guard refuses is not
     * held and retried here but handed back (with false: nothing was typed), and a write that fails
     * is handed back with whether it may have reached the computer ([com.billmongan.herdrdroid.ssh.SendTrace]);
     * either way its pending row is removed, so the queued message is the one place it shows.
     */
    fun sendMessage(pane: Pane, text: String, force: Boolean = false, failed: ((String, Boolean) -> Unit)? = null,
                    bound: BoundSend? = null, delivered: () -> Unit = {}) {
        // 2.2.8: a bound message whose pane has another occupant already is never sent (see [BoundSend]).
        if (bound != null && !bound.occupant.sameCardOccupant(pane)) { refuseBound(bound, current?.id); return }
        if (refuseUnconfirmedSend(pane.id, text)) {
            failed?.invoke(hermesUnconfirmedNote, false)
            return
        }
        // 2.2.7: never truncated. Text too long for one message goes as a checked .txt file.
        when (com.billmongan.herdrdroid.herdr.LongText.plan(text)) {
            is com.billmongan.herdrdroid.herdr.LongText.Plan.Single -> sendOne(pane, text, force, failed, bound, delivered)
            is com.billmongan.herdrdroid.herdr.LongText.Plan.Attachment -> sendAsFile(pane, text, force, failed, delivered, bound)
        }
    }

    /**
     * 2.2.8 (Codex's re-review): a message queued behind a question carries its pane's occupant all the
     * way to the write, through both the short and the long (uploaded file) path and a held retry; it is
     * checked again right before the keys or text go out. [text] is what you typed, for the message box;
     * [queuedId] its queue row, if it still has one.
     */
    data class BoundSend(
        internal val occupant: Pane,
        val text: String,
        val queuedId: Long? = null,
        /** 2.2.17: false for a Send a secret path, dropped on occupant change and never put back in a draft. */
        val restoreDraft: Boolean = true,
        /** 2.2.17: pins a secret path send to the SSH connection the secret was saved on. */
        val connection: Any? = null,
        /** 2.2.17: notified when a non-draft bound send (a secret path) is dropped or refused. */
        val onDropped: ((String?) -> Unit)? = null,
        /** 2.2.17: notified when a post-check write failure leaves delivery uncertain. */
        val onUncertain: (() -> Unit)? = null,
        /** A freshly opened target can precede inventory refresh. The pinned occupant must still be re-read. */
        internal val freshUnlistedTarget: Boolean = false,
        /**
         * 2.2.19: asked with the occupant and again by the transport right before each write; false sends nothing
         * and shows [refusedNote]. The text goes back to the message box, or with [keepRow] its row stays, not sent.
         */
        internal val admitted: (() -> Boolean)? = null,
        internal val refusedNote: String? = null,
        internal val keepRow: Boolean = false,
        internal val state: com.billmongan.herdrdroid.herdr.BoundState = com.billmongan.herdrdroid.herdr.BoundState(),
    ) {
        internal fun admit(): Boolean = (admitted?.invoke() != false).also { state.denied = !it }
        internal val admission: (() -> Boolean)? get() = if (admitted == null) null else ::admit
        internal fun refusal(moved: String): String = if (state.denied) refusedNote ?: moved else moved
    }

    /**
     * A bound message found another occupant in its pane, or its own check refused it ([BoundSend.admitted]): never
     * sent. Its text goes back into the message box of [server], where it was typed (unless non-draft), with the note;
     * a [BoundSend.keepRow] send refused by its check keeps row [pendingId] instead.
     */
    internal fun refuseBound(bound: BoundSend, server: String?, pendingId: Long? = null) {
        val row = pendingId?.let { id -> pendingSends.firstOrNull { it.id == id } }
        if (bound.keepRow && bound.state.denied && row != null) {
            val why = bound.refusal("it was not allowed to go")
            heldThen.putIfAbsent(row.id, row.onDelivered)
            pendingSends = pendingSends.map { if (it.id == row.id) it.copy(waiting = false, awaitingLink = false, undelivered = true, held = why) else it }
            sayOnRow(row.id, why)
            return
        }
        pendingSends = pendingSends.filterNot { it.id == pendingId }
        pendingId?.let(heldThen::remove)
        val paneId = bound.occupant.id
        bound.queuedId?.let(::leaveQueue)
        if (!bound.restoreDraft || com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(bound.text)) {
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: the pane's occupant changed before the write; path dropped, nothing sent")
            bound.onDropped?.invoke(null)
            return
        }
        if (bound.state.putBackOnce()) putBackInDraft(server.orEmpty(), paneId, bound.text)
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: ${if (bound.state.denied) "refused by its own check" else "the pane's occupant changed"} before the write; nothing sent, back to the draft")
        paneFlash(server, paneId, bound.refusal(QUEUED_OCCUPANT_CHANGED), was = null)
    }

    /**
     * 2.2.8 (Codex's re-review 2): a bound message's write. Its pane's occupant is read on the pinned
     * connection (the app's list can be behind), compared with [bound]'s, and the write goes behind
     * the occupant check on the computer ([com.billmongan.herdrdroid.herdr.Herdr.occupantCheckCommand]).
     * False when another occupant is there (read here, or found by the computer): nothing was typed.
     */
    private suspend fun sendBound(h: Herdr, bound: BoundSend, pane: Pane, text: String, connection: Any?, clearBashMode: Boolean): Boolean {
        val conn = connection ?: h.connectionIdentity ?: throw LinkDown(IllegalStateException("not connected"))
        val (fresh, digest) = h.boundOccupant(pane.id, conn) ?: return false
        if (!bound.occupant.sameCardOccupant(fresh) || !bound.admit()) return false
        return try {
            withContext(com.billmongan.herdrdroid.ssh.ChannelNow.MARK) {
                h.sendMessage(pane, text, expectedConnection = conn, occupant = digest,
                    shellOnly = current?.id?.let { it in noPython3 } == true, clearBashMode = clearBashMode, admission = bound.admission)
            }
            true
        } catch (_: com.billmongan.herdrdroid.herdr.OccupantChanged) {
            false
        } catch (_: com.billmongan.herdrdroid.herdr.WriteRevoked) {
            false
        }
    }

    private fun boundMoved(bound: BoundSend?, paneId: String): Boolean {
        if (bound == null) return false
        bound.state.denied = false
        return (bound.connection != null && herdr?.connectionIdentity !== bound.connection) ||
            (pane(paneId)?.let { !bound.occupant.sameCardOccupant(it) } ?: !bound.freshUnlistedTarget) ||
            !bound.admit()
    }

    /**
     * 2.2.7: text too long for one message goes as a .txt file in the computer's inbox, checked by
     * size and SHA-256, then one short message points at it. If the file can't be put there whole,
     * the text waits in the queue, never cut.
     */
    private fun sendAsFile(
        pane: Pane, text: String, force: Boolean, failed: ((String, Boolean) -> Unit)?, delivered: () -> Unit,
        bound: BoundSend? = null, ephemeral: Boolean = false, dropped: (() -> Unit)? = null,
        onPendingId: ((Long) -> Unit)? = null, onChild: ((Job?) -> Unit)? = null,
    ): Job? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: long text, ${bytes.size} bytes as a file")
        val server = current?.id
        // 2.2.19: a send with its own check has no row yet, so one dropped or refused here goes back to its message box.
        val checked = bound?.takeIf { it.admitted != null }
        return act(pane.id, "Couldn't attach the pasted text", input = true, ephemeral = ephemeral,
            dropped = dropped ?: checked?.let { { refuseBound(it, server) } }) { h ->
            if (checked != null && boundMoved(checked, pane.id)) { refuseBound(checked, server); return@act }
            val receipt = try {
                h.uploadVerified("pasted-text.txt", bytes, admission = checked?.admission)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = com.billmongan.herdrdroid.diag.DiagLog.describe(e)
                if (checked != null && (failed == null || e is com.billmongan.herdrdroid.herdr.WriteRevoked)) {
                    refuseBound(checked, server)
                    if (!checked.state.denied) flash("Not sent: the pasted text couldn't be put on the computer whole ($why). It is back in the message box.")
                } else if (failed != null) failed(why, false) else {
                    // Pre-review M4: it waits for a tap (Send immediately), never retried by itself every few seconds.
                    enqueue(pane.id, text)
                    queued.lastOrNull()?.let { q -> updateQueued(q.id) { if (bound != null) it.copy(occupant = bound.occupant) else it }; updateQueued(q.id) { it.copy(needsTap = true,
                        note = "Not sent yet: the pasted text couldn't be put on the computer whole ($why). Tap Send immediately to try again.") } }
                }
                return@act
            }
            com.billmongan.herdrdroid.herdr.SentFiles.remember(receipt.path, text)
            val line = com.billmongan.herdrdroid.herdr.LongText.fileLine(receipt)
            // 2.2.8: the upload can take a while; the file's line goes only to the occupant it was for.
            if (boundMoved(bound, pane.id)) { refuseBound(checkNotNull(bound), server); return@act }
            val child = sendOne(pane(pane.id) ?: pane, line, force, failed, bound, delivered,
                onPendingId = onPendingId, ephemeral = ephemeral, dropped = dropped)
            onChild?.invoke(child)
        }
    }

    internal suspend fun sendBoundOnce(pane: Pane, text: String, bound: BoundSend, delivered: () -> Unit) =
        runTmpSendBoundOnce(
            pane, text, bound, delivered,
            currentConnection = { herdr?.connectionIdentity },
            unconfirmedRefusal = { if (refuseUnconfirmedSend(pane.id, text)) hermesUnconfirmedNote else null },
            dropPending = { id -> pendingSends = pendingSends.filterNot { it.id == id } },
            launchSingle = { f, b, d, pid, dr -> sendOne(pane, text, failed = f, bound = b, delivered = d, onPendingId = pid, ephemeral = true, dropped = dr) },
            launchAttachment = { f, b, d, pid, dr, ch -> sendAsFile(pane, text, false, f, d, b, ephemeral = true, dropped = dr, onPendingId = pid, onChild = ch) },
        )

    private fun sendOne(pane: Pane, text: String, force: Boolean = false, failed: ((String, Boolean) -> Unit)? = null,
                        bound: BoundSend? = null, delivered: () -> Unit = {},
                        onHeld: (() -> Unit)? = null, onPendingId: ((Long) -> Unit)? = null, retryOf: PendingSend? = null,
                        ephemeral: Boolean = retryOf != null, dropped: (() -> Unit)? = null): Job? {
        val serverId = current?.id
        markSent(serverId, pane.id, text)
        lastSentAt = System.currentTimeMillis()
        val pendingId = System.nanoTime()
        onPendingId?.invoke(pendingId)
        // 2.2.19: while this copy goes out, and for a minute once herdr took it, its row's text is not typed to Claude again.
        val guarded = pane.agent.equals("claude", true)
        if (guarded) writing = writing + pendingId
        var acknowledged = false
        fun acknowledge() {
            if (acknowledged) return
            acknowledged = true
            if (guarded) tookCopy(pendingId)
            delivered()
        }
        pendingSends = pendingSends + PendingSend(
            pendingId, pane.id, text, lastSentAt,
            if (transcriptPane == pane.id) sameTextCount(text) else 0,
            hermesTarget = pane.takeIf { it.agent == "hermes" },
            serverId = serverId,
            bound = if (retryOf == null) bound else retryOf.bound,
            recipient = pane,
            onDelivered = ::acknowledge,
        )
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id} (${pane.agent ?: "shell"}, ${pane.status}): ${text.length} chars; link ${link}, ${if (herdr == null) "no client" else "client ready"}")
        fun keepRetry(why: String) {
            val original = retryOf ?: return
            pendingSends = pendingSends.map { if (it.id == pendingId) original.copy(held = why) else it }
        }
        val drop = dropped ?: retryOf?.let { { keepRetry("The connection changed before resending.") } }
        val job = act(pane.id, "Couldn't send", pendingId, ephemeral = ephemeral, dropped = drop) { h ->
            if (pendingSends.none { it.id == pendingId }) return@act
            if (retryOf != null && h.backend != Backend.TUI) {
                keepRetry("The original recipient cannot be verified on this backend.")
                return@act
            }
            val verifyOpenCode = isOpenCode(pane.agent) && h.backend == Backend.TUI
            val verifyHermes = pane.agent == "hermes" && h.backend == Backend.TUI
            var openCodeRead: OpenCodeSendRead? = null
            var clearBashMode = false
            // 2.1.4: a usage command opens a dialog that only Esc closes, so it goes only to an idle
            // agent with an empty input box, and never through a held retry that types it later.
            // 2.1.4: so does Claude's /btw, whose side answer is read into the chat and then closed.
            val btwAsked = com.billmongan.herdrdroid.herdr.btwQuestion(pane.agent, text)
            val opensUsage = com.billmongan.herdrdroid.herdr.opensUsageDialog(pane.agent, text) || btwAsked != null
            run {
                // Behind an earlier held message unless the user explicitly chose Force send.
                val earlier = !force && pendingSends.any { it.isFor(serverId, pane.id) && it.waiting && it.id != pendingId }
                // A usage dialog the app left open is closed first (2.1.4); the send waits for that.
                val leftOpen = usageLeftOpen(pane.id)
                if (leftOpen) closeAppUsage(pane.id, "a send was waiting", automatic = false)
                // Read with its styles (1.4.6), so an agent's dim placeholder isn't taken for typing.
                val screenNow = if (earlier) null else if (verifyOpenCode || verifyHermes) {
                    openCodeRead = try { readOpenCodeForSend(h, pane) } catch (_: HerdrError) { null }
                    openCodeRead?.text
                } else runCatching { h.readStyled(pane.id, sendReadLines(pane.agent)) }.getOrNull()
                // A pane that can't be read first is not typed into blind (1.4.1, from a code review).
                if (boundMoved(bound, pane.id) || bound != null && openCodeRead?.pane?.let { bound.occupant.sameCardOccupant(it) } == false) {
                    if (retryOf != null) { keepRetry(checkNotNull(bound).refusal("The original recipient changed.")); return@act }
                    refuseBound(checkNotNull(bound), serverId, pendingId)
                    return@act
                }
                val now = pane(pane.id) ?: pane
                clearBashMode = com.billmongan.herdrdroid.herdr.claudeEmptyBashMode(now.agent, screenNow)
                val claudeHelper = if (now.agent.equals("claude", true) && !screenNow.isNullOrBlank()) {
                    com.billmongan.herdrdroid.herdr.claudeSubagentView(screenNow)
                } else null
                val why = (if (opensUsage) usageOpenRefusal(pane, pendingId, h) else null) ?: when {
                    earlier -> "an earlier message to it is still waiting"
                    // 2.2.20: never typed to another agent than the one it was written for.
                    bound == null && !pane.agent.isNullOrBlank() && pane.otherHarness(now) -> OTHER_AGENT_HOLD
                    screenNow.isNullOrBlank() -> "its screen couldn't be read first"
                    leftOpen -> USAGE_HOLD
                    usageDialogShown(now.agent, screenNow) -> panelHold(serverId, now, screenNow)
                    now.agent == "hermes" && hermesUsageWaiting(screenNow) -> "Hermes hasn't returned to its composer after Usage"
                    openCodeBackgroundDrawer(now.agent, screenNow) -> "its background drawer is open; close it in Terminal"
                    // 2.2.17: a helper's view queues the text to that helper, not the main session.
                    claudeHelper != null ->
                        "Claude Code is showing the $claudeHelper helper's view, not the main session; switch it back to main in Terminal first"
                    checkedSendBlocked(now, screenNow, openCodeRead) -> "a question is open in it; answer it first"
                    verifyHermes && now.status != Status.WORKING &&
                        com.billmongan.herdrdroid.herdr.inputLineOf(screenNow, "hermes") == null -> "Hermes's composer isn't visible yet"
                    // 2.2.20: typed behind a "!" command, the message would run with it: not even Force send does that.
                    now.agent.equals("claude", true) && com.billmongan.herdrdroid.herdr.claudeBashModeDraft(screenNow) != null ||
                        com.billmongan.herdrdroid.herdr.shellModeDraft(screenNow, now.agent) != null -> DRAFT_HOLD
                    force && !opensUsage -> null
                    else -> holdReason(pane.id, screenNow)
                }
                if (why != null && retryOf != null) {
                    keepRetry(why)
                    return@act
                }
                if (why != null && failed != null) {
                    // Pre-review L7: the reason only, never screen text quoted in it.
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: send now not sent, ${why.replace(Regex("\\(\".*?\"\\)"), "").trim()}; still queued")
                    pendingSends = pendingSends.filterNot { it.id == pendingId }
                    failed(why, false)
                    return@act
                }
                if (why != null && opensUsage) {
                    // Not held for the quiet retry: a held usage command would open its dialog later, unwatched.
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: usage command not sent yet, $why")
                    pendingSends = pendingSends.map { if (it.id == pendingId) it.copy(held = why, waiting = false, undelivered = true, awaitingLink = false) else it }
                    // 2.2.15 (Bill: "no refusals allowed, always fix and proceed"): it is sent again, through this
                    // same send and every check, once the agent is idle with nothing ahead of it ([retryUsageWhenIdle]).
                    val waits = serverId != null && retryUsageWhenIdle(serverId, pane, text, pendingId)
                    val opens = (if (btwAsked != null) "a side-question panel" else "its usage screen") +
                        ", which HerdrDroid opens only when the agent is idle with an empty input box ($why)"
                    serverId?.let { noteSendProblem(it, pane.id, if (waits)
                        "Waiting to send ${text.substringBefore(' ')} to ${pane.agentName}: it opens $opens. It goes by itself once that clears."
                    else "Not sent to ${pane.agentName}: ${text.substringBefore(' ')} opens $opens.") }
                    return@act
                }
                if (why != null) {
                    // Held, then retried quietly (1.4.4, Bill: "have the app do that seamlessly and only
                    // report if it fails"); reported with Resend only if it still can't go in 2 minutes.
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: held, $why; retrying every 2 s for up to 2 min")
                    if (pendingSends.none { it.id == pendingId }) return@act
                    pendingSends = pendingSends.map { if (it.id == pendingId) it.copy(held = why, waiting = true, awaitingLink = false) else it }
                    heldThen[pendingId] = ::acknowledge
                    onHeld?.invoke()
                    startHeldRetry(pane.id)
                    return@act
                }
            }
            // The screen read can suspend while the user removes a reconnect-queued send.
            val pending = pendingSends.firstOrNull { it.id == pendingId } ?: return@act
            if (pending.awaitingLink) {
                pendingSends = pendingSends.map {
                    if (it.id == pendingId) it.copy(awaitingLink = false, at = System.currentTimeMillis()) else it
                }
            }
            // Recorded before it is typed (2.1.4), so a dialog opened just before the app is closed or
            // killed is still closed first by the next check or send.
            val usageRecord = if (opensUsage && serverId != null && pane.agent != null) {
                OpenedUsage(serverId, pane.id, pane.agent, System.currentTimeMillis(), btw = btwAsked).also { o ->
                    saveOpenedUsage(openedUsage.filterNot { it.server == o.server && it.pane == o.pane } + o)
                }
            } else null
            // 2.2.8: the last check before the write (nothing suspends from here to it): a bound message goes
            // only to its own occupant.
            if (boundMoved(bound, pane.id) || bound != null && openCodeRead?.pane?.let { bound.occupant.sameCardOccupant(it) } == false) {
                if (usageRecord != null) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                if (retryOf != null) { keepRetry(checkNotNull(bound).refusal("The original recipient changed.")); return@act }
                refuseBound(checkNotNull(bound), serverId, pendingId)
                return@act
            }
            if (hermesUnconfirmed(pane.id)) {
                if (usageRecord != null) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                if (retryOf != null) { keepRetry(hermesUnconfirmedNote); return@act }
                pendingSends = pendingSends.filterNot { it.id == pendingId }
                keepUnconfirmedDraft(pane.id, text)
                if (bound?.restoreDraft == false) bound.onDropped?.invoke("Hermes is still switching sessions")
                else flash(hermesUnconfirmedNote)
                return@act
            }
            try {
                val checked = openCodeRead
                val writeConnection = bound?.connection ?: checked?.connection
                if (bound != null && h.backend == Backend.TUI) {
                    // 2.2.8 (Codex's re-review 2): the occupant read again on the pinned connection, never
                    // from the app's list, then checked once more on the computer in the write's own command.
                    if (!sendBound(h, bound, checked?.pane ?: pane, text, writeConnection, clearBashMode)) {
                        if (usageRecord != null) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                        if (retryOf != null) { keepRetry(bound.refusal("The original recipient changed.")); return@act }
                        refuseBound(bound, serverId, pendingId)
                        return@act
                    }
                } else if (bound != null && !bound.restoreDraft) {
                    // Non-TUI backends (herdr-core) lack an atomic occupant guard: fail closed for secret paths.
                    if (usageRecord != null) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                    pendingSends = pendingSends.filterNot { it.id == pendingId }
                    bound.onDropped?.invoke("herdr-core cannot verify the pane occupant before sending")
                    return@act
                } else try {
                    withContext(com.billmongan.herdrdroid.ssh.ChannelNow.MARK) {
                        h.sendMessage(checked?.pane ?: pane, text, expectedConnection = writeConnection, clearBashMode = clearBashMode, admission = bound?.admission)
                    }
                } catch (e: com.billmongan.herdrdroid.herdr.WriteRevoked) {
                    // 2.2.19: only a bound send with its own check is refused here; nothing was typed.
                    if (usageRecord != null) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                    refuseBound(bound ?: throw e, serverId, pendingId)
                    return@act
                }
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: delivered to herdr (${h.lastSendRoute})")
                if (opensUsage && serverId != null) usageWaitSince.remove("$serverId|${pane.id}|$text")
                acknowledge()
                // 2.2.15: herdr took it; a lost Enter (the text left in the box) is found and pressed once.
                if (!opensUsage) watchLostEnter(serverId, checked?.pane ?: pane(pane.id) ?: pane, pendingId, text, h)
            } catch (e: Exception) {
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: failed: ${com.billmongan.herdrdroid.diag.DiagLog.describe(e)}")
                // It may still have gone in; the close checks the screen and only presses Esc on the dialog.
                val busy = e is HerdrError && e.exit == com.billmongan.herdrdroid.herdr.NO_CHANNEL
                // 2.2.20: no free channel, so nothing was typed: the message waits like a held one, and the pane is read again before it goes.
                if (busy && retryOf == null && failed == null && !opensUsage && bound?.restoreDraft != false) {
                    if (pendingSends.none { it.id == pendingId }) return@act
                    pendingSends = pendingSends.map { if (it.id == pendingId) it.copy(held = com.billmongan.herdrdroid.herdr.BUSY_HOLD, waiting = true, awaitingLink = false) else it }
                    heldThen[pendingId] = ::acknowledge
                    onHeld?.invoke()
                    startHeldRetry(pane.id)
                    return@act
                }
                if (usageRecord != null && !busy) followOpened(usageRecord)
                if (usageRecord != null && busy) saveOpenedUsage(openedUsage.filterNot { it === usageRecord })
                if (busy && retryOf == null) pendingSends = pendingSends.map {
                    if (it.id == pendingId) it.copy(held = com.billmongan.herdrdroid.herdr.BUSY_HOLD, undelivered = true, awaitingLink = false) else it
                }
                val uncertain = !busy && (e is DeliveryUncertain || (
                    e !is com.billmongan.herdrdroid.herdr.CardCheckFailed &&
                        e !is com.billmongan.herdrdroid.ssh.ConnectionChanged &&
                        kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started == true
                    ))
                if (retryOf != null && !uncertain && e !is CancellationException) keepRetry(friendly(e))
                if (bound != null && !bound.restoreDraft && e !is CancellationException) {
                    if (uncertain) bound.onUncertain?.invoke()
                    else {
                        pendingSends = pendingSends.filterNot { it.id == pendingId }
                        bound.onDropped?.invoke("the send was refused")
                    }
                }
                if (failed != null && e !is CancellationException && bound?.restoreDraft != false) {
                    // Removed first, so a replay of this action after a reconnect finds nothing to send.
                    pendingSends = pendingSends.filterNot { it.id == pendingId }
                    failed(com.billmongan.herdrdroid.diag.DiagLog.describe(e), e is DeliveryUncertain ||
                        kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started == true)
                }
                throw e
            }
            if (usageRecord != null) followOpened(usageRecord)
            readPane(pane.id)
        }
        // Refused, failed, held or queued for the link: no copy went, so the next tap can send it.
        if (job == null) writing = writing - pendingId
        else job.invokeOnCompletion { writing = writing - pendingId }
        return job
    }

    /** 2.2.15: usage commands waiting for their pane, by "server|pane|text", and since when. */
    private val usageWaits = mutableMapOf<String, Job>()
    private val usageWaitSince = mutableMapOf<String, Long>()

    /**
     * 2.2.15: a usage command (or /btw) that couldn't open its panel now is sent again once the pane on
     * [serverId] is idle by [com.billmongan.herdrdroid.herdr.inputStatus], with the same occupant, nothing
     * else of the app's waiting for it and no answer in flight. The resend is a new [sendMessage], so every
     * check of the first one runs again (and its dialog is followed and closed as usual). Its old row
     * [pendingId] goes when the resend starts; if you removed that row first, nothing is sent. Waits at most
     * [menuWaitLimitMs] in all. False when it won't wait (then the note says it wasn't sent).
     */
    private fun retryUsageWhenIdle(serverId: String, pane: Pane, text: String, pendingId: Long): Boolean {
        val key = "$serverId|${pane.id}|$text"
        val now = System.currentTimeMillis()
        val since = usageWaitSince.getOrPut(key) { now }
        if (now - since >= menuWaitLimitMs) { usageWaitSince.remove(key); return false }
        usageWaits.remove(key)?.cancel()
        val job = viewModelScope.launch {
            while (isActive) {
                delay(menuWaitPollMs)
                if (pendingSends.none { it.id == pendingId }) { usageWaitSince.remove(key); return@launch }
                if (System.currentTimeMillis() - since >= menuWaitLimitMs) {
                    usageWaitSince.remove(key)
                    noteSendProblem(serverId, pane.id, "Not sent to ${pane.agentName}: ${text.substringBefore(' ')} waited " +
                        "${menuWaitLimitMs / 60_000} minutes for the agent to be idle with an empty input box. Tap Resend to try again.")
                    return@launch
                }
                if (current?.id != serverId || link != Link.CONNECTED || herdr == null) continue
                val p = pane(pane.id) ?: continue
                if (!p.sameCardOccupant(pane)) { usageWaitSince.remove(key); return@launch }
                if (queueStatus(p).let { it != Status.IDLE && it != Status.DONE } || (p.scrollOffset ?: 0) != 0 || answerInFlight(p.id) ||
                    pendingSends.any { it.isFor(serverId, p.id) && it.id != pendingId && (it.waiting || it.awaitingLink) }) continue
                break
            }
            if (!isActive) return@launch
            usageWaits.remove(key)
            pendingSends = pendingSends.filterNot { it.id == pendingId }
            dismissSendNotice(pane.id)
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: the agent is idle; sending the usage command now")
            sendMessage(pane(pane.id) ?: pane, text)
        }
        usageWaits[key] = job
        job.invokeOnCompletion { if (usageWaits[key] === job) usageWaits.remove(key) }
        return true
    }

    /** Why a message is not typed (2.2.20): its agent left the pane. Seen twice, it goes back to the message box. */
    private val OTHER_AGENT_HOLD = "another agent is in the pane now"

    /** Why a send waits on a usage dialog or /btw panel the app opened (2.1.4). */
    private val USAGE_HOLD = "its usage screen or side-question panel is still open; HerdrDroid is closing it first"
    /** Why a send waits on a usage dialog or /btw panel open in the pane (2.1.4): typing would go nowhere. */
    internal val USAGE_OPEN_HOLD = "its usage screen or side-question panel is open; close it with Esc (or Dismiss) first"

    /** An agent's usage dialog is drawn on [screen], in its known layout or by its close hint (2.1.4). */
    internal fun usageDialogShown(agent: String?, screen: String): Boolean =
        com.billmongan.herdrdroid.herdr.usageScreenShown(agent, screen)

    /**
     * How far back a pane is read before text is typed into it. 2.1.1 (Grok's RC review, H2):
     * Claude's sessions list has its only marker near the top of the screen ("Your session moved to
     * the background", line 6 of the 47-line capture), past a 40-line read, so a Claude pane is read
     * as deep as the chat card's own read and [blocksNormalSend] sees the card there too.
     */
    internal fun sendReadLines(agent: String?): Int = if (agent.equals("claude", true)) NOTIFY_READ_LINES else 40

    /** The quiet retry of held sends, one per (server, pane), so its messages go in the order sent (1.4.4). */
    private val heldJobs = mutableMapOf<Pair<String, String>, Job>()

    private fun startHeldRetry(paneId: String) {
        val server = current?.id ?: return
        val lane = server to paneId
        if (heldJobs[lane]?.isActive == true) return
        val job = viewModelScope.launch {
            while (isActive) {
                // Another server is open (2.1.2): its sends stay held, and resume when it is open again.
                if (current?.id != server) break
                // Only this server's sends (2.1.1): the same pane id on another server is another pane.
                val next = pendingSends.firstOrNull { it.isFor(server, paneId) && it.waiting } ?: break
                retryHeld(next, server)
            }
        }
        heldJobs[lane] = job
        job.invokeOnCompletion { if (heldJobs[lane] === job) heldJobs.remove(lane) }
    }

    /**
     * Back on [serverId] (2.1.2, from the 2.1.1 acceptance): each of its panes with a send still held
     * while another server was open starts its quiet retry again, under the same guards.
     */
    private fun resumeHeldSends(serverId: String) {
        if (current?.id != serverId) return
        pendingSends.filter { it.serverId == serverId && it.waiting }.map { it.paneId }.distinct().forEach(::startHeldRetry)
    }

    /**
     * A problem with a send, shown only in the chat of the pane it was for, on its own server (2.1.2):
     * pane ids repeat across servers, so a global banner showed FixtureB's on FixtureA's w1:p1.
     */
    data class SendNotice(val serverId: String, val paneId: String, val text: String,
                          /** A short note that goes by itself (see [paneFlash]), not a warning to keep. */
                          val passing: Boolean = false)
    var sendNotices by mutableStateOf<List<SendNotice>>(emptyList())
        internal set

    /** The newest send notice for [paneId] on the open server, or null. */
    fun sendNoticeFor(paneId: String): String? =
        current?.id?.let { sid -> sendNotices.lastOrNull { it.serverId == sid && it.paneId == paneId }?.text }

    /**
     * [flash] for one pane (2.2.20): a short note with no message row to sit on, shown only in the chat of [paneId] on
     * [serverId]. It lies over a lasting send warning, which shows again after it. Its five seconds start once that
     * chat is on screen, and it goes unseen when another agent than [was] takes the pane (null: it is about that change)
     * or when that chat is not opened for [UNSEEN_FLASH_MS].
     */
    private fun paneFlash(serverId: String?, paneId: String, text: String, was: Pane? = pane(paneId)) {
        if (serverId == null) return flash(text)
        if (probePane(serverId, paneId)) return
        armRefusedPane(serverId, paneId, text)
        val note = SendNotice(serverId, paneId, text, passing = true)
        sendNotices = sendNotices + note
        viewModelScope.launch {
            fun replaced() = was != null && current?.id == serverId && pane(paneId)?.let { com.billmongan.herdrdroid.herdr.sameHarness(was, it) } == false
            fun shown() = foreground && current?.id == serverId && (screen as? Screen.Agent)?.paneId == paneId
            if (withTimeoutOrNull(UNSEEN_FLASH_MS) { snapshotFlow { replaced() || shown() }.first { it } } != null)
                withTimeoutOrNull(5_000) { snapshotFlow { replaced() }.first { it } }
            sendNotices = sendNotices.filterNot { it === note }
        }
    }

    private val UNSEEN_FLASH_MS = 10 * 60_000L

    /** The notice's own close button: passing notes go alone, so a lasting warning under it shows again. */
    fun closeSendNotice(paneId: String) {
        val top = sendNotices.lastOrNull { it.serverId == current?.id && it.paneId == paneId } ?: return
        if (top.passing) sendNotices = sendNotices.filterNot { it.passing && it.serverId == top.serverId && it.paneId == paneId } else dismissSendNotice(paneId)
    }

    fun dismissSendNotice(paneId: String) {
        val sid = current?.id ?: return
        sendNotices = sendNotices.filterNot { it.serverId == sid && it.paneId == paneId }
    }

    /** The notice of [paneId] that stays until it is settled, under any passing one. */
    private fun lastingNotice(serverId: String?, paneId: String): String? =
        sendNotices.lastOrNull { it.serverId == serverId && it.paneId == paneId && !it.passing }?.text

    /** A refused terminal key, text or view switch: a passing note, unlike a message-send warning. */
    private fun isInputRefusal(text: String?) = text == TERMINAL_INPUT_REFUSAL || text == ARROW_UNVERIFIED_CARD_REFUSAL ||
        text == ARROW_FAILED_READ_REFUSAL || text == VIEW_SWITCH_REFUSAL || text == HELD_KEY_REFUSAL

    /**
     * Shows a refused terminal input in the pane's notice slot, but never over a message-send warning
     * already there: the pane keeps one notice, and that warning is the one the user must not lose.
     */
    internal fun noteInputRefusal(serverId: String, paneId: String, text: String) {
        val shown = lastingNotice(serverId, paneId)
        if (shown != null && !isInputRefusal(shown)) return
        noteSendProblem(serverId, paneId, text)
    }

    /** Takes down a refused-input note once input to [paneId] goes through; a send warning stays. */
    internal fun clearInputRefusal(paneId: String) {
        if (isInputRefusal(lastingNotice(current?.id, paneId))) dismissSendNotice(paneId)
    }

    internal fun noteSendProblem(serverId: String, paneId: String, text: String) {
        if (probePane(serverId, paneId)) return
        if (serverId == current?.id) armRawAnswerIfRefusal(text, paneId)
        sendNotices = sendNotices.filterNot { it.serverId == serverId && it.paneId == paneId } + SendNotice(serverId, paneId, text)
    }

    /** Retries one held send until it goes, times out, or is cancelled (see [HeldSendRetry]). */
    private suspend fun retryHeld(p: PendingSend, server: String) {
        val log = { m: String -> com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${p.paneId}: $m") }
        val agentName = pane(p.paneId)?.agentName ?: "the agent"
        val closeKey = server to p.paneId
        val closeEpoch = writeGate.epoch(closeKey)
        fun closing() = writeGate.isClosing(closeKey) || writeGate.epoch(closeKey) != closeEpoch
        val observation = DraftStash.Observation()
        var missing = 0
        var busy = p.held == com.billmongan.herdrdroid.herdr.BUSY_HOLD
        var otherAgent = 0
        fun forOtherAgent(now: Pane?) = p.bound == null && now != null && !p.recipient?.agent.isNullOrBlank() && p.recipient.otherHarness(now)
        var openCodeRead: OpenCodeSendRead? = null
        var clearBashMode = false
        // 2.2.15: each window after the first checks more slowly, and the send waits on instead of giving up.
        val round = (heldRounds[p.id] ?: 0) + 1
        heldRounds[p.id] = round
        val outcome = com.billmongan.herdrdroid.herdr.HeldSendRetry(everyMs = com.billmongan.herdrdroid.herdr.HeldRearm.everyMs(round)).run(
            // The 2 minutes start when it reaches the front of the pane's queue (from Grok's review).
            startedAt = com.billmongan.herdrdroid.herdr.HeldSendRetry.monotonicMillis(),
            firstWhy = p.held ?: "held",
            cancelled = {
                missing = if (pane(p.paneId) == null) missing + 1 else 0
                otherAgent = if (forOtherAgent(pane(p.paneId))) otherAgent + 1 else 0
                when {
                    hermesUnconfirmed(p.paneId) -> "hermes session unconfirmed"
                    pendingSends.none { it.id == p.id && it.waiting } -> "no longer waiting (cancelled, or the agent's log has it)"
                    current?.id != server -> "the computer changed"
                    p.hermesTarget?.let { original -> pane(p.paneId)?.let { !original.sameCardOccupant(it) } } == true -> "the pane changed"
                    p.bound?.connection != null && herdr?.connectionIdentity !== p.bound.connection -> "the pane changed"
                    p.bound != null && boundMoved(p.bound, p.paneId) && pane(p.paneId) != null -> "the pane changed"
                    otherAgent >= 2 -> OTHER_AGENT_HOLD
                    closing() -> "its tab is being closed"
                    missing >= 3 -> "the pane closed"
                    else -> null
                }
            },
            check = {
                val h = herdr
                val pn = pane(p.paneId)
                when {
                    link != Link.CONNECTED || h == null -> "the computer isn't connected"
                    pn == null -> "the pane isn't listed just now"
                    // A question that came up since is answered first, never typed into (1.4.4); 2.2.14: judged after the
                    // read below ([checkedSendBlocked]), so a stale blocked status with the composer back no longer holds it.
                    pendingSends.any { it.isFor(server, p.paneId) && it.waiting && it.at < p.at && it.id != p.id } -> "an earlier message to it is still waiting"
                    else -> {
                        // Let HeldSendRetry handle read failures and propagate cancellation.
                        val verifyOpenCode = isOpenCode(pn.agent) && h.backend == Backend.TUI
                        val verifyHermes = pn.agent == "hermes" && h.backend == Backend.TUI
                        val checked = if (verifyOpenCode || verifyHermes) readOpenCodeForSend(h, pn) else null
                        openCodeRead = checked
                        val screen = if (verifyOpenCode || verifyHermes) checked?.text ?: return@run "its screen couldn't be read first"
                            else h.readStyled(p.paneId, sendReadLines(pn.agent))
                        noteInputLine(p.paneId, screen)
                        observation.observe(paneDraftOf(screen, pn.agent)?.text, h.connectionIdentity)
                        // Checked again after the read, which can take a while (from Grok's review): a
                        // question or a usage check that began meanwhile is never typed into. Nothing
                        // suspends from here to the send, so neither can begin in between.
                        val after = pane(p.paneId)
                        clearBashMode = com.billmongan.herdrdroid.herdr.claudeEmptyBashMode(after?.agent, screen)
                        when {
                            // Its tab may have been closed during the read.
                            closing() -> "its tab is being closed"
                            // 2.2.20: the app was locked while it waited for a channel.
                            busy && locked -> com.billmongan.herdrdroid.herdr.BUSY_HOLD
                            after == null -> "the pane isn't listed just now"
                            forOtherAgent(after) -> OTHER_AGENT_HOLD
                            // 2.2.8: a bound message waits here until the cancel check sees the change.
                            p.bound != null && (!p.bound.occupant.sameCardOccupant(after) || (p.bound.connection != null && h.connectionIdentity !== p.bound.connection)) -> "the pane changed"
                            // 2.1.4: a usage dialog the app left open is closed first; one open
                            // otherwise is never typed into.
                            usageLeftOpen(p.paneId) -> { closeAppUsage(p.paneId, "a held send was waiting"); USAGE_HOLD }
                            usageDialogShown(after.agent, screen) -> panelHold(server, after, screen)
                            after.agent == "hermes" && hermesUsageWaiting(screen) -> "Hermes hasn't returned to its composer after Usage"
                            openCodeBackgroundDrawer(after.agent, screen) -> "its background drawer is open; close it in Terminal"
                            checkedSendBlocked(after, screen, checked) -> "a question is open in it; answer it first"
                            pn.agent == "hermes" && com.billmongan.herdrdroid.herdr.inputLineOf(screen, "hermes") == null -> "Hermes's composer isn't visible yet"
                            else -> holdReason(p.paneId, screen)
                        }
                    }
                }
            },
            send = {
                busy = true
                deliverHeld(p, clearBashMode)
                log("delivered to herdr (${herdr?.lastSendRoute})")
            },
            log = log,
            acquire = { paneDispatch.acquire(server to p.paneId) },
        )
        if (outcome !is com.billmongan.herdrdroid.herdr.HeldOutcome.TimedOut) {
            heldRounds.remove(p.id)
            noteRecovery(server, p.paneId, null)
        }
        when (outcome) {
            is com.billmongan.herdrdroid.herdr.HeldOutcome.Delivered -> markHeldDelivered(p, server, log)
            is com.billmongan.herdrdroid.herdr.HeldOutcome.TimedOut -> {
                if (pendingSends.none { it.id == p.id && it.waiting }) { heldRounds.remove(p.id); noteRecovery(server, p.paneId, null); return }
                // 2.2.17: a draft that has held the send for a whole window and been unchanged is stashed.
                fun stopStashedSend(uncertain: Boolean) {
                    heldRounds.remove(p.id)
                    noteRecovery(server, p.paneId, null)
                    pendingSends = pendingSends.map { if (it.id == p.id) it.stashFailed(uncertain) else it }
                    noteSendProblem(server, p.paneId, if (uncertain)
                        "Delivery to $agentName is uncertain. Check the pane before sending again."
                    else "Could not send to $agentName. Check the draft before tapping Resend.")
                    if (p.bound?.restoreDraft == false) {
                        if (uncertain) p.bound.onUncertain?.invoke() else p.bound.onDropped?.invoke("the send failed")
                    }
                }
                val stash = try {
                    paneDispatch.run(server to p.paneId) { stashHeldDraft(p, server, outcome.why, observation) }
                } catch (_: DeliveryUncertain) {
                    stopStashedSend(true)
                    return
                }
                if (stash is com.billmongan.herdrdroid.herdr.DraftStash.Outcome.Sent) {
                    if (!stash.sent && p.bound?.state?.denied == true) {
                        heldRounds.remove(p.id)
                        noteRecovery(server, p.paneId, null)
                        refuseBound(p.bound, server, p.id)
                        return
                    }
                    if (!stash.sent) {
                        stopStashedSend(false)
                        return
                    }
                    heldRounds.remove(p.id)
                    if (stash.restored) noteRecovery(server, p.paneId, null)
                    else noteSendProblem(server, p.paneId,
                        "Sent to $agentName, but the draft could not be restored. Tap Copy saved draft to recover it.")
                    markHeldDelivered(p, server, log)
                    return
                }
                if (stash is com.billmongan.herdrdroid.herdr.DraftStash.Outcome.Failed && stash.saved != null) {
                    stopStashedSend(false)
                    return
                }
                // 2.2.15: nothing was typed while it was held, so it keeps waiting (the pane's retry loop takes it
                // up again at once) and goes as soon as the blocker clears; reported only after every window.
                if (com.billmongan.herdrdroid.herdr.HeldRearm.again(round)) {
                    log("still held after window $round: ${outcome.why}; waiting on")
                    pendingSends = pendingSends.map { if (it.id == p.id) it.copy(held = outcome.why, said = it.said.takeIf { _ -> it.held == outcome.why }) else it }
                    noteRecovery(server, p.paneId, com.billmongan.herdrdroid.herdr.HeldRearm.waitingNote(agentName, outcome.why))
                    return
                }
                heldRounds.remove(p.id)
                noteRecovery(server, p.paneId, null)
                pendingSends = pendingSends.map { if (it.id == p.id) it.copy(waiting = false, undelivered = true, held = outcome.why) else it }
                noteSendProblem(server, p.paneId, com.billmongan.herdrdroid.herdr.HeldRearm.gaveUp(agentName, outcome.why))
                if (p.bound?.restoreDraft == false) p.bound.onDropped?.invoke("the send did not complete")
            }
            is com.billmongan.herdrdroid.herdr.HeldOutcome.Failed -> if (outcome.error is HermesSessionUnconfirmed) {
                pendingSends = pendingSends.filterNot { it.id == p.id }
                heldThen.remove(p.id)
                keepUnconfirmedDraft(p.paneId, p.text)
                if (p.bound?.restoreDraft == false) p.bound.onDropped?.invoke("Hermes is still switching sessions")
                else flash(hermesUnconfirmedNote)
            } else if (p.bound != null && outcome.error is BoundOccupantChanged) {
                refuseBound(p.bound, server, p.id)
            } else if (outcome.error is DeliveryUncertain) {
                // 2.2.8 (Codex's re-review 3): the write began, then failed: maybe sent, never resent by itself.
                pendingSends = pendingSends.map { if (it.id == p.id) it.copy(waiting = false, undelivered = true, held = MAY_HAVE_SENT) else it }
                noteSendProblem(server, p.paneId, "Not confirmed: the message to $agentName may have gone in (${outcome.error.message}). Check the agent before sending it again.")
                if (p.bound?.restoreDraft == false) p.bound.onUncertain?.invoke()
                // 2.2.15: if it went in without its Enter, the read proves it and Enter goes once; else it stays as is.
                watchLostEnter(server, pane(p.paneId), p.id, p.text, herdr)
            } else {
                val why = "sending failed (${com.billmongan.herdrdroid.diag.DiagLog.describe(outcome.error)})"
                pendingSends = pendingSends.map { if (it.id == p.id) it.copy(waiting = false, undelivered = true, held = why) else it }
                noteSendProblem(server, p.paneId, "Not sent to $agentName: $why. Tap Resend to try again.")
                if (p.bound?.restoreDraft == false) p.bound.onDropped?.invoke("the send was refused")
            }
            is com.billmongan.herdrdroid.herdr.HeldOutcome.Cancelled -> when {
                // Cancelled by you, or already in the agent's log: nothing to report.
                pendingSends.none { it.id == p.id } -> {}
                // Another server was opened (2.1.2, from the 2.1.1 acceptance): the send stays held on its
                // own server, with nothing reported on the other, and [resumeHeldSends] takes it up again
                // when that server is open. It was never typed, so it is never shown as sent.
                outcome.why == "the computer changed" -> log("kept held for when its server is open again")
                // 2.2.8: a bound message whose pane has another occupant goes back to the message box.
                p.bound != null && outcome.why == "the pane changed" -> {
                    refuseBound(p.bound, server, p.id)
                }
                outcome.why == OTHER_AGENT_HOLD && p.recipient != null -> refuseBound(BoundSend(p.recipient, p.text), server, p.id)
                outcome.why == "hermes session unconfirmed" -> {
                    pendingSends = pendingSends.filterNot { it.id == p.id }
                    heldThen.remove(p.id)
                    keepUnconfirmedDraft(p.paneId, p.text)
                    if (p.bound?.restoreDraft == false) p.bound.onDropped?.invoke("Hermes is still switching sessions")
                    else flash(hermesUnconfirmedNote)
                }
                // The pane closed: reported in its own chat, and kept as not sent (from Grok's review).
                else -> {
                    pendingSends = pendingSends.map { if (it.id == p.id) it.copy(waiting = false, undelivered = true, held = outcome.why) else it }
                    noteSendProblem(server, p.paneId, "Not sent to $agentName: ${outcome.why} before its input line was clear.")
                    if (p.bound?.restoreDraft == false) p.bound.onDropped?.invoke(null)
                }
            }
        }
    }

    /**
     * Writes held message [p], its row claimed for the whole write; a copy herdr took counts at once, before a draft goes back.
     * [clearBashMode] has no default here or below: a caller that forgets it could run a message as a shell command.
     */
    internal suspend fun deliverHeld(p: PendingSend, clearBashMode: Boolean) {
        typingHeld += p.id
        try { typeHeld(p, clearBashMode) } catch (e: Throwable) {
            typingHeld -= p.id
            pendingSends = pendingSends.map { if (it.id == p.id) it.copy(said = null) else it }
            throw e
        }
    }

    private suspend fun typeHeld(p: PendingSend, clearBashMode: Boolean) {
        if (!pane(p.paneId)?.agent.equals("claude", true)) return writeHeld(p, clearBashMode)
        try {
            writing = writing + p.id
            writeHeld(p, clearBashMode)
            tookCopy(p.id)
        } finally { writing = writing - p.id }
    }

    /** [clearBashMode]: the read just before showed Claude's box in an empty "!" mode, which is left first. */
    private suspend fun writeHeld(p: PendingSend, clearBashMode: Boolean) {
        if (hermesUnconfirmed(p.paneId)) throw HermesSessionUnconfirmed()
        val h = herdr ?: throw IllegalStateException("not connected")
        val pn = pane(p.paneId) ?: throw IllegalStateException("the pane closed")
        val verify = h.backend == Backend.TUI && (isOpenCode(pn.agent) || pn.agent == "hermes")
        val checked = if (verify) try { readOpenCodeForSend(h, pn) } catch (_: HerdrError) { null } else null
        val target = checked?.pane ?: pn
        if (p.bound != null && (
                (p.bound.connection != null && h.connectionIdentity !== p.bound.connection) ||
                !p.bound.occupant.sameCardOccupant(target) ||
                checked?.pane?.let { p.bound.occupant.sameCardOccupant(it) } == false
            ))
            throw BoundOccupantChanged()
        val writeConnection = p.bound?.connection ?: checked?.connection
        if (p.bound != null && h.backend == Backend.TUI) {
            if (!sendBound(h, p.bound, target, p.text, writeConnection, clearBashMode)) throw BoundOccupantChanged()
        } else if (p.bound != null && !p.bound.restoreDraft) {
            throw BoundOccupantChanged()
        } else try {
            withContext(com.billmongan.herdrdroid.ssh.ChannelNow.MARK) {
                h.sendMessage(target, p.text, expectedConnection = writeConnection, clearBashMode = clearBashMode, admission = p.bound?.admission)
            }
        } catch (_: com.billmongan.herdrdroid.herdr.WriteRevoked) {
            throw BoundOccupantChanged()
        }
    }

    private suspend fun markHeldDelivered(p: PendingSend, server: String, log: (String) -> Unit) {
        val agentName = pane(p.paneId)?.agentName ?: "the agent"
        val t = System.currentTimeMillis()
        typingHeld -= p.id
        // Cancel tapped while it was being typed (from Grok's review): it went, so say so.
        if (pendingSends.none { it.id == p.id }) {
            log("cancel came while it was being typed: it was sent")
            flash("Sent to $agentName before Cancel took effect")
            readPane(p.paneId)
            return
        }
        pendingSends = pendingSends.map { if (it.id == p.id) it.copy(waiting = false, held = null, at = t, said = it.said?.takeIf { s -> s == ON_ITS_WAY }) else it }
        markSent(server, p.paneId, p.text)
        lastSentAt = t
        heldThen.remove(p.id)?.invoke()
        watchLostEnter(server, pane(p.paneId), p.id, p.text, herdr)
        readPane(p.paneId)
    }

    internal var savedDraftRevision by mutableLongStateOf(0L)
        private set

    private fun removeSavedDraft(key: String) {
        draftStore.edit().remove(key).apply()
        savedDraftRevision++
    }

    internal fun clearSavedPaneDraft(paneId: String, copied: String) {
        val server = current?.id ?: return
        if (savedPaneDraft(paneId) == copied) removeSavedDraft("stash|" + draftKey(server, paneId))
    }

    internal fun savePaneDraft(server: String, paneId: String, text: String): String? = runCatching {
        val key = "stash|" + draftKey(server, paneId)
        val sealed = android.util.Base64.encodeToString(DraftSeal.seal(text.toByteArray()), android.util.Base64.NO_WRAP)
        if (draftStore.contains(key) || !draftStore.edit().putString(key, sealed).commit()) return null
        savedDraftRevision++
        key
    }.getOrNull()

    internal fun savedPaneDraft(paneId: String): String? {
        val server = current?.id ?: return null
        val sealed = draftStore.getString("stash|" + draftKey(server, paneId), null) ?: return null
        return runCatching { String(DraftSeal.open(android.util.Base64.decode(sealed, android.util.Base64.NO_WRAP))) }.getOrNull()
    }

    internal fun stashAllowed(p: PendingSend, server: String, screen: String): Boolean {
        if (current?.id != server || boundMoved(p.bound, p.paneId)) return false
        val agent = pane(p.paneId)?.agent ?: return false
        // 2.2.20: a "!" command put aside leaves the box in "!" mode, where the message would run as a command.
        return detectPrompt(screen, false, agent) == null && !usageDialogShown(agent, screen) &&
            !(agent.equals("claude", true) && com.billmongan.herdrdroid.herdr.claudeBashModeComposer(screen)) &&
            com.billmongan.herdrdroid.herdr.shellModeDraft(screen, agent) == null
    }

    /** Recheck the target after each read, including the reads before clearing and restoring. */
    private suspend fun stashHeldDraft(
        p: PendingSend, server: String, why: String, observation: DraftStash.Observation,
    ): DraftStash.Outcome? {
        if (!isPaneDraftHold(why) || current?.id != server || boundMoved(p.bound, p.paneId)) return null
        val h = herdr ?: return null
        val pn = pane(p.paneId) ?: return null
        val agent = pn.agent ?: return null
        val connection = h.connectionIdentity ?: return null
        fun currentTarget() = herdr === h && h.connectionIdentity === connection &&
            pane(p.paneId)?.sameCardOccupant(pn) == true && current?.id == server &&
            !boundMoved(p.bound, p.paneId)
        val screen = quietly { it.readStyledViewport(p.paneId, connection) } ?: return null
        if (!currentTarget() || !stashAllowed(p, server, screen)) return null
        val draft = paneDraftOf(screen, agent)
        val stableMs = observation.observe(draft?.text, connection)
        val port = HerdrDraftStashPort(h, p.paneId, agent, connection, { fresh, viewport ->
            currentTarget() && fresh.sameCardOccupant(pn) && stashAllowed(p, server, viewport)
        }) { text -> savePaneDraft(server, p.paneId, text) }
        return DraftStash.stashAround(agent, draft, stableMs, port, onRestored = ::removeSavedDraft) {
            if (!currentTarget() || pendingSends.none { it.id == p.id && it.waiting }) throw BoundOccupantChanged()
            deliverHeld(p, clearBashMode = false) // [stashAllowed] refused a box in "!" mode
        }
    }

    // ---- 2.2.15: automatic recovery (card hd2215-auto-recover) ---------------------------------
    // Bill, 2026-12-04: "able to recover when panes are stuck automatically preferably by auto detecting
    // and responding automatically". What the app recovers by itself is shown as one quiet line in the
    // pane's chat ([recoveryNoteFor]), never a dialog; Bill is asked only when recovery runs out, with why.

    /** A line about an automatic recovery, for [paneId] on [serverId] only (pane ids repeat across servers). */
    data class RecoveryNote(val serverId: String, val paneId: String, val text: String)
    var recoveryNotes by mutableStateOf<List<RecoveryNote>>(emptyList())
        private set

    /** The recovery line for [paneId] on the open server, or null. */
    fun recoveryNoteFor(paneId: String): String? =
        current?.id?.let { sid -> recoveryNotes.lastOrNull { it.serverId == sid && it.paneId == paneId }?.text }

    private fun noteRecovery(serverId: String?, paneId: String, text: String?, clearAfterMs: Long = 0L) {
        if (serverId == null) return
        val kept = recoveryNotes.filterNot { it.serverId == serverId && it.paneId == paneId }
        if (text == null) { if (kept.size != recoveryNotes.size) recoveryNotes = kept; return }
        val note = RecoveryNote(serverId, paneId, text)
        recoveryNotes = kept + note
        com.billmongan.herdrdroid.diag.DiagLog.log("recover", "$paneId: $text")
        if (clearAfterMs > 0) viewModelScope.launch {
            delay(clearAfterMs)
            if (note in recoveryNotes) recoveryNotes = recoveryNotes - note
        }
    }

    /** One lost-Enter watch per (server, pane): a newer send's watch replaces an older one's. */
    private val lostEnterJobs = mutableMapOf<Pair<String, String>, Job>()

    /** For tests: whether a lost-Enter watch is running for [paneId] on the open server. */
    internal fun lostEnterWatching(paneId: String): Boolean =
        current?.id?.let { lostEnterJobs[it to paneId]?.isActive } == true

    /**
     * 2.2.15: a message herdr took, whose Enter the agent never saw (its text still sits in the input
     * box, the agent idle, no turn started). The pane is read a few times after the send; only when two
     * reads in a row show exactly the sent text in a bounded box, the agent idle and no question, approval,
     * usage panel or suggestion list open ([LostEnter]), Enter is pressed
     * once through Send draft's own guarded path ([com.billmongan.herdrdroid.herdr.PaneDraftAction.send]:
     * same occupant, the box re-read inside the write permit, and the computer checks the exact screen in
     * the same command as the key). Never a second Enter, never retyped, never into other text.
     */
    private fun watchLostEnter(server: String?, sent: Pane?, pendingId: Long, text: String, h: Herdr?) {
        if (server == null || sent == null || h == null || h.backend != Backend.TUI || sent.agent == null) return
        if (!LostEnter.eligible(text)) return
        val connection = h.connectionIdentity ?: return
        val lane = server to sent.id
        lostEnterJobs[lane]?.cancel()
        val job = viewModelScope.launch {
            val watch = LostEnter.Watch(text)
            // A transport acknowledgement or an unchanged box cannot prove the agent took the message.
            // Require a new, complete user entry after this chat's last known item before deleting text.
            val anchor = transcriptItems.lastOrNull()?.key?.takeIf { transcriptPane == sent.id }
            fun confirmed(): Boolean {
                if (anchor == null || transcriptPane != sent.id) return false
                val before = transcriptItems.indexOfLast { it.key == anchor }
                val latest = transcriptItems.indexOfLast { it is UserItem }
                if (before < 0 || latest <= before) return false
                val entry = transcriptItems[latest] as UserItem
                return !entry.sending && com.billmongan.herdrdroid.herdr.hermesTypedTextOf(entry.text) == text
            }
            fun allowed() = !locked && link == Link.CONNECTED && herdr === h && current?.id == server && h.connectionIdentity === connection
            var lastBox: String? = null
            delay(LostEnter.FIRST_LOOK_MS)
            while (isActive) {
                if (!allowed()) return@launch
                // A removed pending row permits only cleanup backed by an exact log entry.
                if (lane in draftActions || (pendingSends.none { it.id == pendingId } && !confirmed())) return@launch
                val fresh = quietly { c -> if (c === h) c.cardPane(sent.id, connection) else null }
                if (fresh != null && !fresh.sameCardOccupant(sent)) return@launch
                val screen = if (fresh != null) quietly { c -> if (c === h) c.readStyledViewport(sent.id, connection, timeoutSeconds = 3) else null } else null
                if (!allowed()) return@launch
                val verdict = LostEnter.verdict(text, screen, fresh?.agent, fresh?.status)
                val box = if (screen != null && fresh != null) com.billmongan.herdrdroid.herdr.paneDraftOf(screen, fresh.agent)?.text else null
                lastBox = box
                val next = if (verdict == LostEnter.Verdict.SUBMIT && confirmed())
                    LostEnter.Step.Stop("the agent logged this message") else watch.next(verdict, box)
                when (val step = next) {
                    LostEnter.Step.LookAgain -> delay(LostEnter.LOOK_EVERY_MS)
                    is LostEnter.Step.Stop -> {
                        com.billmongan.herdrdroid.diag.DiagLog.log("recover", "${sent.id}: lost-Enter watch ended, ${step.why}")
                        // The whole sent text is still in the box. With the agent now idle, one guarded clear
                        // takes it (never another Enter); while it stays busy Bill is told why, and Send draft
                        // is the way. Only the start of the message is never cleared: no read can tell a
                        // leftover from text Bill typed or pasted since the send, so he is told it was left.
                        val whole = lastBox != null && LostEnter.same(text, lastBox!!)
                        if (!whole && LostEnter.leftoverOf(text, lastBox)) {
                            noteSendProblem(server, sent.id, LostEnter.prefixLeft(sent.agentName))
                        }
                        if (whole) {
                            // What the clear's own reread found in the box, when it got that far.
                            var reread = false
                            var rereadBox: String? = null
                            when (clearLeftoverDraft(server, sent, text, h, connection, ::allowed, ::confirmed) { reread = true; rereadBox = it }) {
                                com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.CLEARED ->
                                    noteRecovery(server, sent.id, LostEnter.cleared(sent.agentName))
                                com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.PARTIAL -> {
                                    noteRecovery(server, sent.id, null)
                                    noteSendProblem(server, sent.id, LostEnter.partiallyCleared(sent.agentName))
                                }
                                else -> if (verdict == LostEnter.Verdict.WAIT) when {
                                    !reread || rereadBox?.let { LostEnter.same(text, it) } == true ->
                                        noteSendProblem(server, sent.id, LostEnter.exhausted(sent.agentName, step.why))
                                    // The box changed by the reread: it is kept, and the note says what it holds now.
                                    LostEnter.leftoverOf(text, rereadBox) ->
                                        noteSendProblem(server, sent.id, LostEnter.prefixLeft(sent.agentName))
                                    else -> com.billmongan.herdrdroid.diag.DiagLog.log("recover", "${sent.id}: the box changed before the clear, left as it is")
                                }
                            }
                        }
                        return@launch
                    }
                    is LostEnter.Step.Press -> {
                        pressLostEnter(server, checkNotNull(fresh), pendingId, text, step.boxText, h, connection, ::allowed, ::confirmed)
                        return@launch
                    }
                }
            }
        }
        lostEnterJobs[lane] = job
        job.invokeOnCompletion { if (lostEnterJobs[lane] === job) lostEnterJobs.remove(lane) }
    }

    /**
     * One bounded attempt to clear a confirmed send's leftover from the input box. Never presses
     * Enter: the message was already delivered, so a remaining draft must go, not go again. Only
     * while the agent looks idle with exactly the whole sent text still in the box;
     * the guarded clear refuses on a changed box, a question, or a busy Hermes composer, in at
     * most [com.billmongan.herdrdroid.herdr.PaneDraftAction.MAX_CLEAR_ROUNDS] rounds. Returns the
     * clear outcome, or null when there was nothing safe to clear. [reread] is told what the box held
     * when the clear read it, so a caller can say why it did not clear.
     */
    private suspend fun clearLeftoverDraft(server: String, shown: Pane, sent: String, h: Herdr, connection: Any, allowed: () -> Boolean, confirmed: () -> Boolean, reread: ((String?) -> Unit)? = null): com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome? {
        val lane = server to shown.id
        if (lane in draftActions) return null
        if (!allowed()) return null
        val pane = quietly { if (it === h) it.cardPane(shown.id, connection) else null } ?: return null
        if (!pane.sameCardOccupant(shown)) return null
        if (pane.status != Status.IDLE && pane.status != Status.DONE) return null
        val screen = quietly { if (it === h) it.readStyledViewport(shown.id, connection, timeoutSeconds = 3) else null } ?: return null
        if (pane.agent == "hermes" && com.billmongan.herdrdroid.herdr.hermesScreenWorking(screen)) return null
        val seen = paneDraftOf(screen, pane.agent)?.text
        reread?.invoke(seen)
        val box = seen?.takeIf { LostEnter.same(sent, it) } ?: return null
        if (!confirmed()) return null
        draftActions = draftActions + (lane to "clear")
        return try {
            paneDraftAction.clear(server, shown, box, allowed, lostEnterPort(server, shown, h, connection, allowed))
        } finally {
            draftActions = draftActions - lane
            draftReadFor = null
        }
    }

    private fun lostEnterPort(server: String, shown: Pane, h: Herdr, connection: Any, allowed: () -> Boolean) =
        object : com.billmongan.herdrdroid.herdr.PaneDraftAction.Port {
            override suspend fun pane(id: String) = quietly { if (it === h) it.cardPane(id, connection) else null }
            override suspend fun viewport(id: String) =
                quietly { if (it === h) it.readStyledViewport(id, connection, timeoutSeconds = 3) else null }
            override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
                if (!allowed()) return false
                val bound = quietly { client -> if (client === h) client.boundOccupant(id, connection) else null }
                    ?.takeIf { sameKeyOccupant(shown, it.first) && it.first.scrollOffset == 0 } ?: return false
                if (!allowed()) return false
                return h.sendCheckedDraftKeys(id, keys, viewport, bound.second, connection, permit, agent = shown.agent)
            }
            override fun linkLost(error: LinkDown) { if (herdr === h) this@AppViewModel.linkLost(error) }
            override suspend fun pause(ms: Long) = delay(ms)
        }

    private suspend fun pressLostEnter(server: String, shown: Pane, pendingId: Long, text: String, boxText: String, h: Herdr, connection: Any, allowed: () -> Boolean, confirmed: () -> Boolean) {
        val lane = server to shown.id
        if (lane in draftActions) return
        draftActions = draftActions + (lane to "send")
        noteRecovery(server, shown.id, LostEnter.recovering(shown.agentName))
        // A transcript read may finish while the guarded Enter is in flight.
        fun canPress() = allowed() && !confirmed() && pendingSends.any { it.id == pendingId }
        val port = lostEnterPort(server, shown, h, connection, ::canPress)
        val outcome = try {
            paneDraftAction.send(server, shown, boxText, ::canPress, port, sent = text)
        } finally {
            draftActions = draftActions - lane
            draftReadFor = null
        }
        com.billmongan.herdrdroid.diag.DiagLog.log("recover", "${shown.id}: lost Enter, ${outcome.name.lowercase()} (${boxText.length} chars)")
        when (outcome) {
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.SENT -> {
                pendingSends = pendingSends.map {
                    if (it.id == pendingId) it.copy(undelivered = false, waiting = false, held = null, at = System.currentTimeMillis()) else it
                }
                sendNotices = sendNotices.filterNot { it.serverId == server && it.paneId == shown.id }
                noteRecovery(server, shown.id, LostEnter.recovered(shown.agentName), clearAfterMs = 10_000L)
            }
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.UNCERTAIN -> {
                // The log can confirm delivery independently even when Enter's acknowledgement was lost.
                when (clearLeftoverDraft(server, shown, boxText, h, connection, allowed, confirmed)) {
                    com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.CLEARED ->
                        noteRecovery(server, shown.id, LostEnter.cleared(shown.agentName))
                    com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.PARTIAL -> {
                        noteRecovery(server, shown.id, null)
                        noteSendProblem(server, shown.id, LostEnter.partiallyCleared(shown.agentName))
                    }
                    else -> {
                        noteRecovery(server, shown.id, null)
                        noteSendProblem(server, shown.id, LostEnter.uncertain(shown.agentName))
                    }
                }
            }
            // Nothing was typed (the box changed, a question came up, the agent got busy): the draft card stays.
            else -> noteRecovery(server, shown.id, null)
        }
        if (herdr === h && current?.id == server) readPane(shown.id)
    }

    /** How many 2-minute windows each held send has waited (see [com.billmongan.herdrdroid.herdr.HeldRearm]). */
    private val heldRounds = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    /** Explicit terminal input, not an answer to a rendered card. */
    fun sendKeys(paneId: String, vararg keys: String) {
        // Bill 2026-12-06: navigation and answer keys always reach the pane; only typed text is held while unconfirmed.
        if (refuseUnconfirmedSend(paneId, pureKey = true)) return
        act(paneId, "Couldn't send the key", input = true) { h ->
            val answers = pane(paneId)?.let { shownStatus(it) } == Status.NEEDS_YOU && !com.billmongan.herdrdroid.ui.ChatFallback.navigationOnly(keys.toList())
            val key = current?.id.orEmpty() to paneId
            h.sendKeys(paneId, *keys)
            answeredByKeys(paneId, keys.toList())
            if (answers) terminalAnswers[key] = android.os.SystemClock.elapsedRealtime()
            readPane(paneId)
        }
    }

    internal data class TerminalFrame(
        val source: CardTarget,
        val live: Pane,
        val text: String,
        val unwrappedChatText: String?,
        val capturedAt: Long,
    )
    private var paintedTerminal by mutableStateOf<TerminalFrame?>(null)
    internal var terminalReadProblem by mutableStateOf<String?>(null)
        private set
    private var terminalReadSequence = 0L
    private var lastTerminalRead = 0L

    internal fun terminalFrame(paneId: String): TerminalFrame? =
        paintedTerminal?.takeIf { it.source.pane.id == paneId && it.source.isCurrent(it.source.client) }

    internal fun clearTerminalFrame() {
        lastTerminalRead = ++terminalReadSequence
        paintedTerminal = null
        terminalReadProblem = null
        terminalHistoryState = null
    }

    /**
     * 2.2.19 (Bill: "Make sure I can scroll up in terminal view as far as I want"): the Terminal view's
     * rows above its live tail, read from herdr's scrollback a page at a time
     * ([com.billmongan.herdrdroid.herdr.TerminalScrollback]). [prepended] rows were just added above
     * (the view keeps its place by that much); [seq] counts loads.
     */
    internal data class TerminalHistory(
        val paneId: String,
        val client: Herdr,
        val livePane: String,
        val scrollback: com.billmongan.herdrdroid.herdr.TerminalScrollback = com.billmongan.herdrdroid.herdr.TerminalScrollback(),
        val loading: Boolean = false,
        val problem: String? = null,
        val prepended: Int = 0,
        val seq: Int = 0,
    )
    private var terminalHistoryState by mutableStateOf<TerminalHistory?>(null)

    internal fun terminalHistory(paneId: String): TerminalHistory? = terminalHistoryState?.takeIf { h ->
        terminalFrame(paneId)?.let { it.source.client === h.client && it.live.id == h.livePane } == true && h.paneId == paneId
    }

    /** Reads the next older page of the Terminal view's history ([older]), or the next newer one after a gap. */
    internal fun loadTerminalHistory(paneId: String, older: Boolean = true) {
        val frame = terminalFrame(paneId) ?: return
        val held = terminalHistory(paneId)
        if (held?.loading == true) return
        val start = held ?: TerminalHistory(paneId, frame.source.client, frame.live.id)
        val sb = start.scrollback
        val range = when {
            !sb.loaded -> null
            older -> sb.olderRange() ?: return
            else -> sb.newerRange() ?: return
        }
        terminalHistoryState = start.copy(loading = true, problem = null)
        viewModelScope.launch {
            val page = quietly { h ->
                if (h !== frame.source.client) null else h.readHistoryRows(frame.live.id, range, frame.source.connection)
            }
            val now = terminalHistoryState
            if (now == null || now.paneId != paneId || now.client !== start.client || now.livePane != start.livePane) return@launch
            val next = page?.let { sb.withPage(it) }
            terminalHistoryState = when {
                page == null -> now.copy(loading = false, problem = "herdr didn't send its older lines")
                // herdr let go of its oldest rows and the row numbers moved: start again from the bottom.
                next == null -> now.copy(loading = false, scrollback = com.billmongan.herdrdroid.herdr.TerminalScrollback(), seq = now.seq + 1, prepended = 0)
                else -> now.copy(loading = false, scrollback = next, seq = now.seq + 1,
                    // Rows just added above where he is reading: the new older page, or on the first read every
                    // row shown above the tail (-1, which the view counts itself).
                    prepended = if (!sb.loaded) -1 else if (older) next.pages.first().let {
                        com.billmongan.herdrdroid.herdr.TerminalScrollback(listOf(it), cols = next.cols).rows().size } else 0)
            }
        }
    }

    internal suspend fun readTerminalPane(paneId: String, chatView: Boolean = false) {
        val target = cardTarget(paneId) ?: return
        val attempt = ++terminalReadSequence
        // 2.2.13 (codex rereview3 BLOCK 1): a frame read while (or across) a tall-Ask arrow scan shows a
        // transient focus. It is never published, and a frame from before the scan is refused for keys after it.
        val epochAtStart = tallScanEpoch
        fun isCurrent() = attempt > lastTerminalRead && target.isCurrent(target.client) &&
            tallScanEpoch == epochAtStart && !scanningTallAsk.contains("${target.server}|${target.pane.id}")
        var problem: String? = null
        val result = quietly { h ->
            if (h !== target.client || !isCurrent()) return@quietly null
            try {
                val (_, frame) = h.readTerminalFrame(target.pane, target.connection) { live ->
                    val raw = readPaneScreen(h, live.id, 200, live.scrollOffset, target.connection)
                    val capturedAt = System.currentTimeMillis()
                    val hermesChat = live.agent.equals("hermes", true) ||
                        com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(live)
                    val unwrapped = if (chatView && hermesChat && isCurrent())
                        h.readUnwrappedChat(live.id, 200, target.connection) else null
                    TerminalFrame(target, live, raw, unwrapped, capturedAt)
                }
                frame
            } catch (e: HerdrError) {
                problem = e.message?.take(120)
                null
            }
        }
        result?.let { tallScanEpochOfFrame[it] = epochAtStart }
        if (!isCurrent()) return
        lastTerminalRead = attempt
        paintedTerminal = result
        terminalReadProblem = if (result == null) problem ?: "the terminal could not be verified" else null
        if (terminalAnswerWatch(paneId) != null) readPane(paneId)
    }

    internal class TerminalAnswerWatch(
        val frame: TerminalFrame,
        var previous: Prompt?,
        val alert: AlertOrigin?,
        val alertJob: Job?,
        var openCodePermission: Boolean = previous?.openCodePermission == true,
    ) {
        var status by mutableStateOf<Status?>(null)
        var alertResolved = false
    }

    internal var terminalAnswerWatch by mutableStateOf<TerminalAnswerWatch?>(null)
    private data class TerminalDismissal(val watch: TerminalAnswerWatch, val status: Status)
    private val terminalDismissals = androidx.compose.runtime.mutableStateMapOf<Pair<String, String>, TerminalDismissal>()
    private val terminalDismissalReads = mutableSetOf<Pair<String, String>>()

    internal fun terminalAnswerWatch(paneId: String): TerminalAnswerWatch? =
        terminalAnswerWatch?.takeIf { it.frame.source.pane.id == paneId && it.frame.source.isCurrent(it.frame.source.client) }

    private fun TerminalDismissal.matches(pane: Pane): Boolean {
        val source = watch.frame.source
        return current?.id == source.server && herdr === source.client &&
            source.client.connectionIdentity === source.connection && pane.sameCardOccupant(source.pane)
    }

    internal fun resumeTerminalAnswerWatch(paneId: String): TerminalAnswerWatch? {
        val source = cardTarget(paneId) ?: return null
        val prior = terminalDismissals[source.server to paneId]?.takeIf { it.matches(source.pane) } ?: return null
        val frame = prior.watch.frame.copy(source = source)
        return TerminalAnswerWatch(frame, null, null, null, prior.watch.openCodePermission).also {
            it.status = prior.status
            it.alertResolved = true
            terminalAnswerWatch = it
        }
    }

    private fun terminalAnswerStatus(pane: Pane, server: String?): Status? {
        if (server != current?.id || server == null) return null
        if (foreground) {
            terminalAnswerWatch(pane.id)?.takeIf { it.frame.source.pane.sameCardOccupant(pane) }?.status?.let { return it }
        }
        return terminalDismissals[server to pane.id]?.takeIf { it.matches(pane) }?.status
    }

    /**
     * A pane can keep reporting the old wait after the user leaves its chat. Keep the verified
     * badge until native status catches up. If it still says blocked, check its next live view
     * before the watcher can restore or notify a different question.
     */
    private fun reconcileTerminalDismissal(serverId: String, serverLabel: String, pane: Pane, client: () -> Herdr?) {
        val key = serverId to pane.id
        val dismissal = terminalDismissals[key] ?: return
        if (!dismissal.matches(pane) || pane.status != Status.NEEDS_YOU) {
            terminalDismissals.remove(key)
            return
        }
        if (locked || foreground && terminalAnswerWatch(pane.id) != null || !terminalDismissalReads.add(key)) return
        viewModelScope.launch {
            try {
                fun current() = terminalDismissals[key] === dismissal && !locked &&
                    client() === dismissal.watch.frame.source.client && dismissal.matches(pane) &&
                    this@AppViewModel.pane(pane.id)?.let { dismissal.matches(it) } == true
                val live = readTerminalAnswerViewport(dismissal.watch, ::current, watchingInventory = true) ?: return@launch
                if (current() && live.status == Status.NEEDS_YOU) {
                    terminalDismissals.remove(key)
                    noticeChanges(serverId, serverLabel, listOf(pane), client = client)
                }
            } finally {
                terminalDismissalReads.remove(key)
            }
        }
    }

    internal data class TerminalAnswerRead(val live: Pane, val raw: String, val prompt: Prompt?, val status: Status)

    /** Recent terminal output is useful for display. Only a bracketed live viewport may retire its question. */
    internal suspend fun readTerminalAnswerViewport(
        watch: TerminalAnswerWatch, current: () -> Boolean, watchingInventory: Boolean = false,
    ): TerminalAnswerRead? {
        val frame = watch.frame
        val source = frame.source
        val version = versionOf(source.pane.id)
        val (live, raw) = quietly(allowBackground = watchingInventory) { h ->
            if (h !== source.client || !current()) return@quietly null
            val first = h.cardPane(frame.live.id, source.connection) ?: return@quietly null
            if (!first.sameCardOccupant(frame.live) || first.scrollOffset != 0 || !current()) return@quietly null
            val raw = h.readStyledViewport(first.id, source.connection).takeIf { it.isNotBlank() } ?: return@quietly null
            val last = h.cardPane(first.id, source.connection) ?: return@quietly null
            if (!last.sameCardOccupant(first) || last.scrollOffset != 0) return@quietly null
            last to raw
        } ?: return null
        if (!current()) return null
        val text = com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw)
        val agent = live.agent
        val composer = if (isOpenCode(agent)) openCodeSessionComposerEmpty(raw) || openCodeEmptyComposer(raw)
            else com.billmongan.herdrdroid.herdr.inputLineOf(raw, agent, menuWrite = true)?.let {
                it.isEmpty() || live.status in setOf(Status.IDLE, Status.DONE, Status.WORKING)
            } == true
        val working = com.billmongan.herdrdroid.herdr.composerFooterSaysWorking(raw, agent)
        val parsed = if (agent == "pi" && live.status == Status.WORKING) activePiQuestion(text, version)
            else detectPrompt(
                if (agent.equals("claude", true)) com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(raw) else raw,
                blocked = live.status == Status.NEEDS_YOU && !composer && !working,
                agent,
                version,
            )
        val dialog = parsed ?: if (agent == "claude")
            com.billmongan.herdrdroid.herdr.claudeReviewPreview(text, null) else null
        val permissionRan = dialog == null && isOpenCode(agent) && watch.openCodePermission &&
            openCodePermissionRan(raw)
        val hooksClosed = dialog == null && agent == "codex" && watch.previous?.codexHooksReview == true &&
            codexHooksBrowserPassive(raw)
        if (dialog == null && !permissionRan && !hooksClosed &&
            (!composer && !working || com.billmongan.herdrdroid.herdr.showsQuestionDialog(text)))
            return TerminalAnswerRead(live, raw, null, Status.NEEDS_YOU).takeIf { watchingInventory }
        val status = when {
            dialog != null -> Status.NEEDS_YOU
            working || permissionRan && "Press ctrl+b to move running work to the background" in text -> Status.WORKING
            live.status == Status.NEEDS_YOU || live.status == Status.UNKNOWN -> Status.IDLE
            else -> live.status
        }
        return TerminalAnswerRead(live, raw, dialog, status)
    }

    internal fun applyTerminalQuestionStatus(watch: TerminalAnswerWatch, read: TerminalAnswerRead) {
        val source = watch.frame.source
        val previous = watch.previous
        val key = source.server to source.pane.id
        if (read.prompt == null && read.live.status == Status.NEEDS_YOU)
            terminalDismissals[key] = TerminalDismissal(watch, read.status)
        else terminalDismissals.remove(key)
        val changed = read.prompt == null || previous == null ||
            !com.billmongan.herdrdroid.herdr.cardAnswerStillFits(previous, read.prompt) &&
            previous.copy(selected = null) != read.prompt.copy(selected = null)
        if (changed && !watch.alertResolved) {
            // Leave a different notification posted while the viewport was being read alone.
            if (alertJobs[key] === watch.alertJob && alertOrigins[key] === watch.alert) {
                alertJobs.remove(key)?.cancel()
                alertOrigins.remove(key)
                Notify.clear(getApplication<Application>(), source.server, source.pane.id)
            }
            watch.alertResolved = true
            questionsFeed.poke()
        }
        watch.previous = read.prompt
        read.prompt?.let { watch.openCodePermission = it.openCodePermission }
        watch.status = read.status
    }

    private fun terminalFrameMatches(paneId: String, frame: TerminalFrame?, client: Herdr) =
        frame != null && frame.source.isCurrent(client) &&
            tallScanEpochOfFrame[frame] == tallScanEpoch &&
            !scanningTallAsk.contains("${frame.source.server}|$paneId") &&
            terminalFrame(paneId)?.let { com.billmongan.herdrdroid.herdr.sameOccupant(frame.live, it.live) } == true

    /** Background/Ctrl+Enter from Terminal tracks stable pane ID and agent harness, ignoring cwd/session/screen redraws. */
    private fun terminalBackgroundFrameMatches(paneId: String, frame: TerminalFrame?, client: Herdr) =
        frame != null && frame.live.id == paneId && frame.source.isCurrent(client) { a, b -> a.id == b.id && sameKeyOccupant(a, b) } &&
            tallScanEpochOfFrame[frame] == tallScanEpoch &&
            !scanningTallAsk.contains("${frame.source.server}|$paneId") &&
            paintedTerminal?.takeIf {
                it.live.id == paneId && it.source.isCurrent(it.source.client) { a, b -> a.id == b.id && sameKeyOccupant(a, b) } &&
                    sameKeyOccupant(frame.live, it.live)
            } != null

    /** Keys use the same verified terminal that supplied the displayed screen. [delivered] runs when the keys
     *  were sent, [finished] when the following read is done (2.2.17: the model pick's step outcome). */
    internal fun sendTerminalKeys(paneId: String, frame: TerminalFrame?, vararg keys: String,
        delivered: () -> Unit = {}, finished: () -> Unit = {}) =
        sendTerminalInput(paneId, frame, delivered, finished, typing = false,
            navigation = com.billmongan.herdrdroid.ui.ChatFallback.navigationOnly(keys.toList())) { h, live, connection, current ->
            h.sendTerminalKeys(live, keys.toList(), connection, current)
            answeredByKeys(paneId, keys.toList())
        }

    private fun answeredByKeys(paneId: String, keys: List<String>) {
        if (!com.billmongan.herdrdroid.ui.ChatFallback.navigationOnly(keys)) current?.id?.let { answeredElsewhere(it, paneId) }
    }

    /**
     * 2.2.17 round 3: switch the Claude Code input view. The keys are never computed from the
     * displayed screen alone: a fresh read is forced, pinned to the shown frame's occupant
     * ([reverifiedTerminalFrame] with a non-null frame), and the keys are recomputed on that
     * read by target label with an empty composer required. Any drift refuses with no write.
     */
    internal fun sendClaudeViewSwitch(
        paneId: String,
        shown: TerminalFrame?,
        targetLabel: String,
        occupant: Pane? = shown?.live,
    ) {
        if (occupant == null || refuseUnconfirmedSend(paneId, pureKey = true)) return
        val refusal = VIEW_SWITCH_REFUSAL
        // With no server open there is no pane notice to key it to, so only vm.error can carry it.
        val server = current?.id ?: run { error = refusal; return }
        // The pane's send notice, so the refusal shows on the agent screen where the switch was asked for.
        fun refuse() = noteInputRefusal(server, paneId, refusal)
        val liveNow = pane(paneId)
        if (liveNow == null || !com.billmongan.herdrdroid.herdr.sameOccupant(occupant, liveNow)) {
            refuse()
            return
        }
        viewModelScope.launch {
            val fresh = reverifiedTerminalFrame(paneId, shown, typing = false) ?: run { refuse(); return@launch }
            if (!com.billmongan.herdrdroid.herdr.sameOccupant(occupant, fresh.live)) {
                refuse()
                return@launch
            }
            if (detectPrompt(fresh.text, blocked = false, fresh.live.agent, versionOf(paneId))?.forCard() != null) {
                refuse()
                return@launch
            }
            val keys = com.billmongan.herdrdroid.herdr.claudeViewSwitchKeys(fresh.text, targetLabel)
                ?: run { refuse(); return@launch }
            clearInputRefusal(paneId)
            dispatchTerminalInput(paneId, fresh, {}, {}) { h, live, connection, current ->
                h.sendTerminalKeys(live, keys, connection, current)
            }
        }
    }

    /**
     * 2.2.15 (Bill, 2026-12-04: "I can't hit down arrow with any effect"): the key buttons of a card the app shows
     * for reading (its arrows, Space, Enter and digits under the dialog's rows) are terminal keys. Before, they went
     * the card-answer way, which takes no keys for such a card, so they did nothing (Hermes) or were refused (the
     * others). Now each goes as Terminal's keys go: after a fresh read of the pane shows the very dialog [card]
     * shows, under the same occupant check, once.
     */
    internal fun sendCardReviewKey(paneId: String, card: Prompt, key: String, occupant: Pane? = null) =
        sendTerminalInput(paneId, null, expected = card, occupant = occupant,
            navigation = com.billmongan.herdrdroid.ui.ChatFallback.navigationOnly(listOf(key))) { h, live, connection, current ->
            h.sendTerminalKeys(live, listOf(key), connection, current)
            answeredByKeys(paneId, listOf(key))
        }

    /** Paste literal text. Enter is a separate, explicit terminal action. */
    internal fun pasteTerminalText(paneId: String, frame: TerminalFrame?, text: String,
        finished: () -> Unit = {}, delivered: () -> Unit = {},
    ) {
        if (text.isEmpty()) { finished(); return }
        sendTerminalInput(paneId, frame, delivered, finished, typing = true) { h, live, connection, current ->
            h.pasteTerminalText(live, text, connection, current)
            answeredByKeys(paneId, listOf(text)) // a digit can be the answer
        }
    }

    /**
     * 2.2.14 (Bill: "terminal view also refused" while a card showed): text from the message box typed into the
     * pane as at the keyboard (no Enter), under the same verified-terminal and occupant checks as a key.
     */
    internal fun sendTerminalText(paneId: String, frame: TerminalFrame?, text: String) = pasteTerminalText(paneId, frame, text)

    /** 2.2.14: how long a key or text waits for a tall-Ask scan to end before it is refused. */
    @Volatile internal var terminalScanWaitMs = 8_000L

    /**
     * 2.2.14 (Bill: keys failed with "wait for a verified read" during and after a tall-Ask scan): when the
     * shown frame is stale (a scan ran or is running, or none is painted yet), wait for the scan to end,
     * read the terminal again, and use that frame if it is the same occupant. Null when it can't be verified.
     */
    private suspend fun reverifiedTerminalFrame(paneId: String, shown: TerminalFrame?, typing: Boolean, expected: Prompt? = null, occupant: Pane? = null,
        navigation: Boolean = false): TerminalFrame? {
        val server = current?.id ?: return null
        val scanKey = "$server|$paneId"
        val deadline = System.currentTimeMillis() + terminalScanWaitMs
        while (scanningTallAsk.contains(scanKey) && System.currentTimeMillis() < deadline) delay(50)
        if (scanningTallAsk.contains(scanKey) || current?.id != server) return null
        readTerminalPane(paneId)
        val fresh = terminalFrame(paneId)?.takeIf { terminalFrameMatches(paneId, it, it.source.client) } ?: return null
        val agent = fresh.live.agent
        fun dialog(f: TerminalFrame) = detectPrompt(f.text, blocked = false, agent, versionOf(paneId))?.forCard()
        // 2.2.19 (Bill: "I couldn't down arrow in terminal view for that question"): arrows, Space and Tab only move
        // the highlight or tick a box, which the next key can undo, and the highlight a dialog shows changes with
        // every one of them (a multi-select's ticks too). So they need only the same occupant on a fresh read, never
        // the exact dialog the stale frame or card showed. Enter, digits, Esc and text keep the dialog checks below.
        // The dialog itself must still be the one shown, apart from those changes ([sameDialogFamily]): a key never
        // goes into another question (2.2.15). The raw-key panel sends against its painted frame, so it is checked
        // the same way.
        if (navigation) return fresh.takeIf {
            (occupant == null || com.billmongan.herdrdroid.herdr.sameOccupant(occupant, it.live)) && when {
                expected != null -> listOf(false, true).any { b -> com.billmongan.herdrdroid.herdr.sameDialogFamily(expected,
                        detectPrompt(it.text, blocked = b, agent, versionOf(paneId))) }
                shown != null -> com.billmongan.herdrdroid.herdr.sameOccupant(shown.live, it.live) &&
                    com.billmongan.herdrdroid.herdr.sameDialogFamily(dialog(shown), dialog(it))
                else -> true
            }
        }
        if (shown == null) {
            // Nothing was shown to press against: a key goes only where no dialog is waiting for it.
            // grok's review, finding 4: typed text as a key: never into a dialog the user was not shown.
            // 2.2.15: or into the very dialog the user was shown on its card ([sendCardReviewKey]): never a closed
            // or replaced one, nor another occupant (final review, agy finding 3).
            if (expected != null) return fresh.takeIf { com.billmongan.herdrdroid.herdr.reviewKeyFits(expected, occupant, it.live, it.text, versionOf(paneId)) }
            return fresh.takeIf { dialog(it) == null }
        }
        if (!com.billmongan.herdrdroid.herdr.sameOccupant(shown.live, fresh.live)) return null
        // codex REREVIEW2213TQ BLOCK 1 still holds: a key never lands on a dialog other than the one shown,
        // or on another highlighted row of it. The scan restores the focus it found, so this is the same.
        return fresh.takeIf { dialog(shown) == dialog(it) }
    }

    private fun sendTerminalInput(paneId: String, shown: TerminalFrame?, delivered: () -> Unit = {},
        finished: () -> Unit = {}, typing: Boolean = false, expected: Prompt? = null, occupant: Pane? = null,
        ephemeral: Boolean = false, dropped: (() -> Unit)? = null,
        onUncertain: (() -> Unit)? = null, revoked: () -> Boolean = { false }, stepAdmitted: () -> Boolean = { false },
        navigation: Boolean = false,
        send: suspend (Herdr, Pane, Any, () -> Boolean) -> Unit,
    ) {
        if (revoked() || refuseUnconfirmedSend(paneId, pureKey = !typing)) { finished(); return }
        val refusal = TERMINAL_INPUT_REFUSAL
        if (shown != null && terminalFrameMatches(paneId, shown, shown.source.client)) {
            clearInputRefusal(paneId)
            dispatchTerminalInput(paneId, shown, delivered, finished, ephemeral, dropped, onUncertain, revoked, stepAdmitted, navigation, send)
            return
        }
        // With no server open there is no pane notice to key it to, so only vm.error can carry it.
        val server = current?.id ?: run { error = refusal; finished(); return }
        viewModelScope.launch {
            val fresh = reverifiedTerminalFrame(paneId, shown, typing, expected, occupant, navigation)
            if (revoked()) { finished(); return@launch }
            // The pane's send notice, so the refusal shows on the agent screen where the input was made.
            if (fresh == null) { noteInputRefusal(server, paneId, refusal); finished(); return@launch }
            com.billmongan.herdrdroid.diag.DiagLog.log("terminal", "$paneId: terminal input waited for a fresh verified frame")
            clearInputRefusal(paneId)
            dispatchTerminalInput(paneId, fresh, delivered, finished, ephemeral, dropped, onUncertain, revoked, stepAdmitted, navigation, send)
        }
    }

    private fun dispatchTerminalInput(paneId: String, frame: TerminalFrame, delivered: () -> Unit, finished: () -> Unit,
        ephemeral: Boolean = false, dropped: (() -> Unit)? = null,
        onUncertain: (() -> Unit)? = null, revoked: () -> Boolean = { false }, stepAdmitted: () -> Boolean = { false },
        navigation: Boolean = false,
        send: suspend (Herdr, Pane, Any, () -> Boolean) -> Unit,
    ) {
        fun stillShowing(h: Herdr) = !revoked() && terminalFrameMatches(paneId, frame, h)
        act(paneId, "Couldn't send terminal input", input = true, ephemeral = ephemeral, dropped = dropped) { h ->
            try {
                val agent = frame.live.agent
                val previous = openCardText(paneId)?.let { cardParse(paneId, it) }
                    ?: detectPrompt(frame.text, blocked = false, agent, versionOf(paneId))
                val watch = terminalAnswerWatch(paneId)
                val alertKey = frame.source.server to paneId
                val alert = alertOrigins[alertKey]
                val alertJob = alertJobs[alertKey]
                val answers = !navigation && (previous != null || shownStatus(frame.source.pane) == Status.NEEDS_YOU)
                send(h, frame.live, frame.source.connection) { stillShowing(h) }
                if (answers) terminalAnswers[alertKey] = android.os.SystemClock.elapsedRealtime()
                delivered()
                if (!stillShowing(h)) return@act
                if (h.backend == Backend.TUI && hasStableOccupant(frame.live) &&
                    (previous != null || shownStatus(frame.source.pane) == Status.NEEDS_YOU || watch != null)) {
                    lastAppliedPaneRead = ++paneReadSequence
                    terminalAnswerWatch = TerminalAnswerWatch(frame, previous, alert, alertJob,
                        previous?.openCodePermission ?: watch?.openCodePermission ?: false).also {
                        it.status = watch?.status
                    }
                }
                // An ephemeral step (2.2.17) skips the trailing read inside the send lane; the caller reads the screen itself.
                if (!ephemeral) readTerminalPane(paneId)
            } catch (e: Throwable) {
                if (onUncertain != null) {
                    val started = kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started == true
                    val ambiguous = when (e) {
                        is DeliveryUncertain -> true
                        is LinkDown -> started
                        is HerdrError -> false
                        else -> !com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput(e) && (started || stepAdmitted())
                    }
                    if (ambiguous) onUncertain()
                }
                throw e
            } finally {
                finished()
            }
        }
    }

    /** Keep dispatch identity, not the history signature (which groups different steps of a dialog). */
    private val answeredCards = mutableMapOf<Pair<String, String>, Pair<Prompt, Long>>()

    /** When keys or text other than highlight moves last went from the terminal into a pane that asked (2.2.20). */
    private val terminalAnswers = HashMap<Pair<String, String>, Long>()

    /** The pane's question was answered moments ago, on its card or in the terminal. */
    private fun justAnswered(key: Pair<String, String>): Boolean = answeredAt(key) != null

    private fun answeredAt(key: Pair<String, String>): Long? = listOfNotNull(answeredCards[key]?.second, terminalAnswers[key]).maxOrNull()
        ?.takeIf { android.os.SystemClock.elapsedRealtime() - it < ANSWER_HOLD_MS }

    private fun rememberCardAnswer(serverId: String, paneId: String, card: Prompt) {
        answeredCards[serverId to paneId] = card to android.os.SystemClock.elapsedRealtime()
    }

    /** 2.2.20: the last question read in each pane ([CardCache]) and the answers on their way to one ([HeldAnswer]); memory only. */
    internal val cardCache = CardCache()
    internal val heldAnswers = androidx.compose.runtime.mutableStateMapOf<Pair<String, String>, HeldAnswer>()
    /** A held answer's wait, on a background clock as [submitReceiptPause]. */
    @Volatile internal var heldAnswerPause: suspend (Long) -> Unit = { ms -> withContext(Dispatchers.Default) { delay(ms) } }

    internal fun recentAnswerAge(serverId: String, paneId: String, matches: (Prompt) -> Boolean): Long? {
        val (was, at) = answeredCards[serverId to paneId] ?: return null
        return (android.os.SystemClock.elapsedRealtime() - at).takeIf { it < ANSWER_HOLD_MS && matches(was) }
    }




    /** A card answered this recently is not answered again: the agent may not have redrawn yet (1.4.8). */
    private val ANSWER_HOLD_MS = 8_000L

    internal var answeringCards by mutableStateOf<Set<Pair<String, String>>>(emptySet())

    fun answerInFlight(paneId: String): Boolean = answerInFlightImpl(paneId)

    fun answerInFlight(serverId: String, paneId: String): Boolean = answerInFlightImpl(serverId, paneId)

    // Includes the particular connection and visit so leaving and returning cannot re-arm a send.
    // [occupant] binds a message to the same terminal and agent session, not just the pane (2.0.1 finding 1).
    internal data class VoiceTarget(
        val server: String, val client: Herdr, val connection: Any, val visit: Long,
        val pane: String, val agent: String, val cwd: String,
        val occupant: Occupant,
    )

    internal fun voiceTarget(): VoiceTarget? = voiceTargetImpl()

    internal val voiceComposerDrafts = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()

    internal fun noteVoiceComposerDraft(server: String, pane: String, hasDraft: Boolean) = noteVoiceComposerDraftImpl(server, pane, hasDraft)

    internal val promptRelay by lazy {
        com.billmongan.herdrdroid.herdr.PromptRelay(paneDispatch, ::relayPort, writeGate, laneClear = { s, p -> promptTurnClear(s, p) }) { serverId, paneId ->
            promptTurnClear(serverId, paneId) && fleetStates[serverId]?.panes?.singleOrNull { it.id == paneId }
                ?.let(::idleForRelay) == true
        }
    }

    internal val boardStore by lazy {
        val storage = getApplication<Application>().getSharedPreferences("plugin-boards", android.content.Context.MODE_PRIVATE)
        BoardStore({ storage.getString("boards", null) }) {
            check(storage.edit().putString("boards", it).commit()) { "Could not save the Board queue." }
        }
    }
    internal var boardBack: Screen = Screen.Home
    internal data class BoardConnection(
        val client: Herdr, val identity: Any, val root: String?, val endpoint: BoardEndpoint?,
        val present: Boolean = root != null,
        /** 2.2.13: what the Board page offers when this server has no ready board. */
        val offer: BoardSetupKind? = null,
    ) {
        val setupOffered: Boolean get() = offer?.mode != null
    }
    internal val boardConnections = mutableStateMapOf<String, BoardConnection>()
    internal val boardProbeJobs = mutableMapOf<String, Job>()
    internal val boardProbeRetry = mutableMapOf<String, BoardProbeRetry>()
    internal val boardLocks = mutableMapOf<String, Mutex>()
    internal val boardErrors = mutableStateMapOf<String, String>()
    internal val boardRefreshing = mutableStateMapOf<String, Boolean>()
    internal val boardSetupStatus = mutableStateMapOf<String, BoardSetupStatus>()
    internal val boardDisabledRetry = mutableMapOf<String, Any>()
    internal data class BoardSetupTarget(
        val server: Server, val client: Herdr, val identity: Any,
        val kind: BoardSetupKind = BoardSetupKind.NO_PLUGIN,
    )

    internal fun boardSetupTarget(server: Server): BoardSetupTarget? = boardSetupTargetImpl(server)

    /** 2.2.13: one Board page row for a saved server that has no ready board. */
    internal fun boardSetupRow(server: Server): com.billmongan.herdrdroid.ui.BoardSetupRow = boardSetupRowImpl(server)

    internal fun boardSetupRows(): List<com.billmongan.herdrdroid.ui.BoardSetupRow> = boardSetupRowsImpl()

    /** Runs the setup a person confirmed on the Board page, only if the server still makes that same offer
     *  over the same connection. Otherwise nothing runs: the page says so and rechecks the server. */
    internal fun confirmBoardSetup(row: com.billmongan.herdrdroid.ui.BoardSetupRow) = confirmBoardSetupImpl(row)

    internal var boardSetupScriptText: String? = null


    internal fun setUpBoard(target: BoardSetupTarget) = setUpBoardImpl(target)

    internal fun dismissBoardSetupStatus(server: String) = dismissBoardSetupStatusImpl(server)

    internal val hasBoard: Boolean get() = servers.any { boardAvailable(it.id) }

    /** 2.2.13: the Board page also opens when a server only offers to set one up. */
    internal val boardPageAvailable: Boolean get() = hasBoard || servers.any { boardConnections[it.id]?.offer?.mode != null }

    internal fun boardAvailable(server: String): Boolean = boardAvailableImpl(server)

    internal fun openBoard() = openBoardImpl()

    internal fun leaveBoard() = leaveBoardImpl()



    internal fun readyBoardEndpoint(server: String): BoardEndpoint? = readyBoardEndpointImpl(server)

    internal fun refreshBoards(ids: List<String>) = refreshBoardsImpl(ids)

    internal fun replayBoardEdits(server: String) = replayBoardEditsImpl(server)

    internal suspend fun refreshBoard(server: String, read: Boolean = true) = refreshBoardImpl(server, read)

    /** The effect that calls this is cancelled when Board leaves the screen or goes behind. */
    internal suspend fun watchBoard(server: String, endpoint: BoardEndpoint) = watchBoardImpl(server, endpoint)

    internal suspend fun boardDetail(server: String, id: String): BoardDetail? = boardDetailImpl(server, id)

    internal fun boardEditFailed() = boardEditFailedImpl()

    internal data class RemotePromptTarget(
        val route: com.billmongan.herdrdroid.herdr.PromptRelay.Target,
        val origin: String?, val visit: Long, val screen: Screen,
    )

    internal suspend fun bindRemotePrompt(session: Session): RemotePromptTarget? = bindRemotePromptImpl(session)

    internal fun remotePromptCurrent(target: RemotePromptTarget): Boolean = remotePromptCurrentImpl(target)

    internal suspend fun sendRemotePrompt(target: RemotePromptTarget, text: String, allowed: () -> Boolean) = sendRemotePromptImpl(target, text, allowed)

    // ---- 2.1.5/2.2.0: cross-server messages approved on the phone ------------------------------
    //
    // The 2.1.4 "Listen for agent proposal" menu, its one-time code and its copied instructions are
    // gone. An agent asked in chat for a cross-server send renders a frame with a code it picks
    // (CrossServerFrame); the open pane's read finds it and shows a card. 2.2.0 (Bill: "have it send
    // a code and then have HerdrDroid pop up a yes/no menu to approve and then if approved it sends
    // that code synthetically to proceed"): the card also opens a Yes/No dialog, and Yes (or Approve
    // on the card) hands the frame's own code to the confirm path (approveCrossServer), bound to the
    // proposal's id, code and destination. The user no longer types the code, and the code is never
    // typed into any pane. The code on the agent's screen proves nothing by itself: the consent is
    // the tap on the phone.

    internal enum class CrossServerState { PENDING, SENDING, SENT, REFUSED, FAILED, DRAFT, CANCELLED, EXPIRED }

    internal data class CrossServerCard(
        /** Server, pane and code: one card per code per pane. */
        val id: String,
        val source: CardTarget,
        val code: String,
        /** The destination as the frame names it. */
        val requested: String,
        val text: String,
        /** Wall-clock deadline: ten minutes after the frame was first seen. */
        val deadline: Long,
        val choice: Session? = null,
        val state: CrossServerState = CrossServerState.PENDING,
        val note: String? = null,
        /**
         * 2.2.2: why the last try was refused, on a card pending again after it. A card that was
         * never tried has none and shows Approve; one with a refusal shows Retry, and Force Send
         * when the refusal is one forcing may pass ([crossServerForceable]).
         */
        val refusal: RelayRefusal? = null,
        /** 2.2.19: when the app last tried it without asking (0: never); a passing refusal is tried again after [RelayFloodLimit.RETRY_MS]. */
        val autoAt: Long = 0,
        /** 2.2.19: why it waits for Deliver on its card: never sent by itself, never asked about in a dialog. */
        val hold: RelayHold? = null,
        /** 2.2.19: the chat log shows the frame as the agent's own whole message ([com.billmongan.herdrdroid.herdr.standaloneFrame]). */
        val standalone: Boolean = false,
        /** 2.2.19: the message as the card shows it, when that is not [text]: a suspected secret is taken out. */
        val shown: String = text,
    ) {
        val held get() = hold != null
    }

    internal enum class RelayHold { FLOOD, SECRET, NOT_STANDALONE }


    internal var crossServerCards by mutableStateOf<List<CrossServerCard>>(emptyList())
    internal var crossServerClock: () -> Long = System::currentTimeMillis
    internal val crossServerCodes = com.billmongan.herdrdroid.herdr.CrossServerCodeLedger(
        { prefs.crossServerCodes }, { prefs.crossServerCodes = it })
    internal var crossServerExpiry: Job? = null
    internal var crossServerPermit: WritePermit? = null
    /** Proposals whose dialog the user put aside (Back): they stay on their cards, with Approve and Cancel. */
    internal var crossServerDeferred by mutableStateOf<Set<String>>(emptySet())
    /** 2.2.19: messages delivered without asking, per source pane. */
    internal val crossServerFlood = com.billmongan.herdrdroid.herdr.RelayFloodLimit(
        { prefs.crossServerFlood }, { prefs.crossServerFlood = it })







    /** Pending cards past their ten minutes become Expired; their codes are spent. */
    internal fun expireCrossServerCards() = expireCrossServerCardsImpl()

    /** The cards for this pane's chat, on the server open now. */
    internal fun crossServerCardsFor(paneId: String): List<CrossServerCard> = crossServerCardsForImpl(paneId)

    /**
     * Agents on other connected Fleet servers that the phone can relay to, whatever their status. The
     * card's choices and the frame's destination are resolved against these; sending still needs the
     * chosen one to be idle.
     */
    internal fun crossServerReachable(card: CrossServerCard): List<Session> = crossServerReachableImpl(card)


    /** The reachable agents the frame's destination names: by "<agent> on <server>" as agents are told, else by the agent's name alone. */
    internal fun crossServerMatches(card: CrossServerCard): List<Session> = crossServerMatchesImpl(card)

    /** What the user may pick from: the matches when more than one, every reachable agent when none, nothing when exactly one. */
    internal fun crossServerChoices(card: CrossServerCard): List<Session> = crossServerChoicesImpl(card)


    internal fun chooseCrossServerDestination(card: CrossServerCard, choice: Session) = chooseCrossServerDestinationImpl(card, choice)

    internal fun cancelCrossServerCard(card: CrossServerCard) = cancelCrossServerCardImpl(card)

    /** Takes a finished card off the chat. Its code stays spent. */
    internal fun closeCrossServerCard(card: CrossServerCard) = closeCrossServerCardImpl(card)

    /**
     * What a Yes/No dialog (or a card's Approve) was shown and may approve: one proposal by its id
     * and code, to the destination shown. A dialog keeps the approval it was opened with, so it can
     * never approve a newer proposal, another code or a destination it did not show.
     */
    internal data class CrossServerApproval(val id: String, val code: String, val server: String, val pane: String)

    /** The approval for a pending card with a destination; null otherwise. */
    internal fun crossServerApprovalOf(card: CrossServerCard): CrossServerApproval? = crossServerApprovalOfImpl(card)

    /**
     * The proposal to ask about in a dialog in this pane's chat: the newest pending one with a
     * destination that the user has not put aside, only while its pane is open, the app is in front
     * and unlocked, and within its ten minutes. Older ones wait on their cards and come up in turn.
     * 2.2.20: the one that is open already ([keep]) stays while it can still be asked about.
     */
    internal fun crossServerDialogFor(paneId: String, keep: String? = null): CrossServerCard? = crossServerDialogForImpl(paneId, keep)

    /** Back on the dialog: the proposal stays on its card, pending, and its dialog does not come back by itself. */
    internal fun deferCrossServerDialog(card: CrossServerCard) = deferCrossServerDialogImpl(card)

    /**
     * Yes on the dialog or Approve on the card. The app supplies the frame's code itself to the
     * confirm path, nothing is typed anywhere, and the code never reaches a pane. Refused (false,
     * nothing sent) when the proposal is gone, finished, expired, has another code or destination
     * than [approval], or its pane is no longer the one open. True when delivery started.
     */
    internal fun approveCrossServer(approval: CrossServerApproval): Boolean = approveCrossServerImpl(approval)

    /** 2.2.2: Force Send is offered on a pending card whose last try found the destination busy (working or background work). */
    internal fun crossServerForceOffered(card: CrossServerCard): Boolean = crossServerForceOfferedImpl(card)

    /**
     * 2.2.2: Send anyway on Force Send's dialog. The same binding as [approveCrossServer] (this
     * proposal's id, code and destination, its pane still open), and only while Force Send is
     * offered. It delivers at most once, the same way: the code is spent before anything is typed.
     * The relay then skips only its idle and background-work checks; every other check still runs.
     */
    internal fun forceCrossServer(approval: CrossServerApproval): Boolean = forceCrossServerImpl(approval)






    // ---- 2.2.7: cross-server pane reads (herdr/PaneRead.kt, ui/PaneReadPanel.kt) -----------------

    /** The captures, in the app's private storage only. */
    internal val paneReadStore by lazy {
        val app = getApplication<Application>()
        com.billmongan.herdrdroid.herdr.PaneReadStore(java.io.File(app.filesDir, "pane-reads"), shared = java.io.File(app.cacheDir, "shared"))
    }

    /** Tries of a pane read's attachment send to a busy pane, 2.5 s apart. */


    private val paneReadPort = object : com.billmongan.herdrdroid.herdr.PaneReadRequests.Port<CardTarget> {
        override fun enabled() = agentMessagingEnabled && agentMessagingForeground && !locked
        override fun sourceCurrent(source: CardTarget) = crossServerSourceCurrent(source)
        override fun servers() = this@AppViewModel.servers.let { all -> all.map { s ->
            val label = com.billmongan.herdrdroid.store.agentServerLabel(s, all)
            com.billmongan.herdrdroid.herdr.PaneReadServer(
                s.id, listOfNotNull(s.name.trim().takeIf { it.isNotEmpty() }, label).distinct(), label,
                own = s.id == current?.id, connected = paneReadClient(s.id) != null,
                panes = fleetStates[s.id]?.panes.orEmpty(),
            )
        } }
        override suspend fun livePane(server: com.billmongan.herdrdroid.herdr.PaneReadServer, pane: Pane): Pane? {
            val h = paneReadClient(server.id) ?: return null
            return h.relayPane(pane.id, h.connectionIdentity ?: return null)
        }
        override suspend fun read(server: com.billmongan.herdrdroid.herdr.PaneReadServer, pane: Pane, lines: Int?): String {
            val h = paneReadClient(server.id) ?: throw HerdrError("not connected", 0)
            return if (lines == null) h.readVisible(pane.id, preserveGlyphs = true) else h.read(pane.id, lines, preserveGlyphs = true)
        }
        override suspend fun deliver(
            source: CardTarget, capture: com.billmongan.herdrdroid.herdr.PaneCapture, message: String, allowed: () -> Boolean,
        ): String? = deliverPaneRead(source, capture, message, allowed)
        override fun log(message: String) = com.billmongan.herdrdroid.diag.DiagLog.log("relay", message)
    }


    internal val paneReads by lazy {
        com.billmongan.herdrdroid.herdr.PaneReadRequests(paneReadPort, crossServerCodes, paneReadStore, viewModelScope) { crossServerClock() }
    }


    // ---- 2.1.4: telling agents about cross-server messaging ------------------------------------

    private val noticeLedger = com.billmongan.herdrdroid.herdr.NoticeLedger(
        { prefs.crossServerNoticeLedger }, { prefs.crossServerNoticeLedger = it })
    internal var noticeClock: () -> Long = System::currentTimeMillis
    internal val notifier = com.billmongan.herdrdroid.herdr.CrossServerNotifier(noticeLedger, { noticeClock() })
    /** Off in tests that drive [noticeTick] themselves. */
    internal var noticeLoopAllowed = true
    /**
     * The wait between notice passes. It suspends without holding the main thread: no work is
     * queued on the main looper while it waits. Tests replace it, so no real 30-second delay loop
     * runs in a test that does not ask for one.
     */
    internal var noticeTicker: suspend () -> Unit = { delay(NOTICE_TICK_MS) }
    internal var noticeLoop: Job? = null
    internal val noticeLock = Mutex()
    internal val noticeForced = mutableSetOf<String>()



    /** "Tell agents now": the next tick ignores the hourly limit for every agent, and only that. */
    fun tellAgentsNow() = tellAgentsNowImpl()

    /**
     * An agent as text other agents receive name it: its session name and the server's
     * agent-facing label (the server's name, or "server N"; never the account, host or port).
     */
    internal fun agentFacingName(s: Session): String = agentFacingNameImpl(s)

    /** The candidates with the notice each would get: names of agents on other servers only. */
    internal fun noticeCandidates(): List<Pair<Session, com.billmongan.herdrdroid.herdr.CrossServerNotifier.Candidate>> = noticeCandidatesImpl()

    /** One pass: each due agent gets the notice through the guarded send paths, one at a time. */
    internal suspend fun noticeTick() = noticeTickImpl()


    internal enum class NoticeOutcome { POSSIBLY_SENT, HELD, REFUSED }
    internal data class NoticeDelivery(
        val outcome: NoticeOutcome,
        val why: String = "",
        val confirm: (suspend () -> Boolean)? = null,
        /** Held because its screen shows a usage limit, or because a question or dialog is open (2.2.15). */
        val limited: String? = null,
        val waiting: Boolean = false,
        val unread: Boolean = false,
    )

    /** What one "Tell agents" pass did on one server (2.2.15): sent, held for a limit, held for a question. */
    data class NoticeSummary(val sent: Int = 0, val limited: List<String> = emptyList(), val waiting: List<String> = emptyList(),
        val unread: List<String> = emptyList())

    /** The last pass's summary per server id, for Settings. */
    var noticeSummary by mutableStateOf<Map<String, NoticeSummary>>(emptyMap())
        internal set

    /** 2.2.15: "include limited panes" for the next pass; off by default, never saved. */
    var noticeIncludeLimited by mutableStateOf(false)
    internal var noticeIncludeNow = false



    internal suspend fun sendVoiceMessage(target: VoiceTarget, text: String, allowed: () -> Boolean): String = sendVoiceMessageImpl(target, text, allowed)

    internal suspend fun voiceReplySnapshot(target: VoiceTarget): com.billmongan.herdrdroid.voice.VoiceReplySnapshot? = voiceReplySnapshotImpl(target)

    internal data class VoiceCardRead(val prompt: Prompt?)

    internal fun voiceCardTarget(): CardTarget? = voiceCardTargetImpl()

    internal fun voiceCardCurrent(target: CardTarget): Boolean = voiceCardCurrentImpl(target)

    internal suspend fun readVoiceCard(target: CardTarget): VoiceCardRead? = readVoiceCardImpl(target)

    /** If Chat already shows an actionable card, a spoken option must mean the same thing on it. */
    internal fun voiceCardFitsChat(target: CardTarget, live: Prompt): Boolean = voiceCardFitsChatImpl(target, live)

    // Fleet discovery is read-only. A drawer row or cached status alone cannot verify a card.
    internal suspend fun readListedVoiceCard(session: Session): VoiceCardRead? = readListedVoiceCardImpl(session)



    // ---- The Questions view (2.2.8) -----------------------------------------------------------

    /**
     * 2.2.8: a card target for a pane on the open server while the Questions view is open. The same
     * client, connection, server, visit and occupant binding as the open pane's [cardTarget], so an
     * answer from the view goes through the same checks (fresh read, occupant, screen digest).
     * Leaving the view (or opening a pane) changes the visit, and a target made here goes stale.
     */
    internal fun questionsCardTarget(paneId: String, serverId: String? = current?.id): CardTarget? {
        if (screen != Screen.Questions || locked) return null
        val id = serverId ?: return null
        if (!serverLive(id)) return null
        val client = clientFor(id) ?: return null
        return CardTarget(client, client.connectionIdentity ?: return null, id,
            paneVisit, paneOn(id, paneId)?.takeUnless { it.isProbe } ?: return null, questionsVisit)
    }

    /** 2.2.8: the Questions view's visit: bumped on every way into or out of it, and when it is hidden. */
    private var questionsVisit = 0L

    /** The target an entry for [src] answers through: the open server's pane only, with the same occupant; else null. */
    internal fun questionTargetFor(src: com.billmongan.herdrdroid.questions.QuestionSource): CardTarget? =
        questionsCardTarget(src.pane.id, src.serverId)?.takeIf { it.pane.sameCardOccupant(src.pane) }

    /**
     * The panes needing you now, on the open server and the watched ones, as the drawer lists them;
     * and, as candidates, Oh My Pi and pi panes herdr calls working, whose approval or Ask dialog
     * waits while herdr says so (the pane's card shows them whatever herdr reports).
     */
    private fun questionSources(): List<com.billmongan.herdrdroid.questions.QuestionSource> =
        sessions().filterNot { it.pane.isProbe }.mapNotNull {
            val waiting = it.status == Status.NEEDS_YOU
            val candidate = !waiting && it.status == Status.WORKING && it.pane.agent?.lowercase() in QUESTION_CANDIDATE_AGENTS
            if (!waiting && !candidate) null
            else com.billmongan.herdrdroid.questions.QuestionSource(it.server.id, it.server.label, it.current, it.pane, candidate = candidate,
                connection = if (serverLive(it.server.id)) clientFor(it.server.id)?.connectionIdentity else null)
        }

    /**
     * One pane read for the Questions view, over the server's shared connection: the target bound
     * first (open server only), then the pane's own record and its live viewport, read until the same
     * dialog shows twice. Styled where the highlight is only a colour (OpenCode, Muse); a tall Claude
     * dialog rebuilt whole as its card does. Null when the read failed; [QuestionRead.unreadable] when
     * this pane can't be read at all; [QuestionRead.timedOut] when the dialog never read the same twice.
     */
    private suspend fun readQuestionSource(src: com.billmongan.herdrdroid.questions.QuestionSource): com.billmongan.herdrdroid.questions.QuestionRead? {
        val session = sessions().firstOrNull { it.server.id == src.serverId && it.pane.id == src.pane.id && it.current == src.current } ?: return null
        val (server, pane) = session
        if (pane.isProbe) return null
        val client = clientFor(server.id) ?: return null
        val connection = client.connectionIdentity ?: return null
        fun unreadable(why: String) = com.billmongan.herdrdroid.questions.QuestionRead(null, null, unreadable = why)
        if (client.backend != Backend.TUI) return unreadable("This computer's herdr can't show the pane's screen to the app. Open the pane to answer.")
        if (pane.terminalId == null && pane.sessionId == null) return unreadable("The app can't tell which agent is in this pane. Open the pane to answer.")
        val target = questionTargetFor(src)
        val version = versionOf(pane.id).takeIf { session.current }
        fun stillCurrent() = !locked && !probePane(server.id, pane.id) &&
            (foreground || !server.overWebSocket) && clientFor(server.id) === client &&
            client.connectionIdentity === connection &&
            if (session.current) current == server && link == Link.CONNECTED && pane(pane.id)?.sameCardOccupant(pane) == true
            else fleetStates[server.id]?.let { it.server == server && it.error == null &&
                it.panes.singleOrNull { other -> other.id == pane.id }?.sameCardOccupant(pane) == true } == true
        return try {
            if (!stillCurrent()) return null
            val fresh = client.cardPane(pane.id, connection)
                ?: return unreadable("The pane is scrolled back at the computer, so its question isn't on screen. Open the pane to answer.")
            if (!stillCurrent() || !pane.sameCardOccupant(fresh)) return null
            val agent = fresh.agent
            val blocked = fresh.status == Status.NEEDS_YOU
            val claude = agent.equals("claude", true)
            val styled = com.billmongan.herdrdroid.herdr.isOpenCode(agent) || agent.equals("muse", true)
            val gate = com.billmongan.herdrdroid.herdr.QuestionConfirm()
            var reviewPreview: Prompt? = null
            for (n in 0..com.billmongan.herdrdroid.herdr.FALLBACK_READS) {
                if (n > 0) delay(VOICE_CONFIRM_PAUSE_MS)
                // 2.2.19: a big pane's read can miss the 5 s limit: one wider read before the read counts as failed.
                var raw = try { client.readStyledViewport(pane.id, connection) } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    if (!stillCurrent()) return null
                    client.readStyledViewport(pane.id, connection, timeoutSeconds = 9)
                }
                if (!stillCurrent()) return null
                var plain = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw))
                var parseText = when {
                    claude -> com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(raw)
                    styled -> raw
                    else -> plain
                }
                var parsed = when {
                    plain.isBlank() -> null
                    agent == "pi" -> activePiQuestion(plain, version)
                        ?: if (blocked) detectPrompt(parseText, true, agent, version) else null
                    else -> HermesTelegramPrompt.forPane(detectPrompt(parseText, blocked, agent, version), fresh)
                }
                val cachedTall = if (parsed?.claudeExitControl == true) null else cachedTallClaudeAsk(src.serverId, fresh, raw)
                if (cachedTall != null) {
                    plain = cachedTall.first
                    raw = cachedTall.first
                    parseText = cachedTall.second ?: cachedTall.first
                    parsed = HermesTelegramPrompt.forPane(detectPrompt(parseText, blocked, agent, version), fresh)
                } else if (claude && (
                        (parsed != null && parsed.topOffScreen && (parsed.choices.isNotEmpty() || parsed.claudeAsk || com.billmongan.herdrdroid.herdr.claudeClippedAskReview(plain) != null)) ||
                        com.billmongan.herdrdroid.herdr.claudeTallAskNeedsRecovery(plain, parsed)
                    )) {
                    val recovered = recoverTallClaudeAsk(
                        h = client,
                        connection = connection,
                        serverId = src.serverId,
                        pane = fresh,
                        liveViewport = raw,
                        shownText = plain,
                        blocked = blocked,
                        version = version,
                        allowArrowScan = questionsArrowScanAllowed(target, session.current, blocked),
                        stillCurrent = { stillCurrent() && screen == Screen.Questions },
                        navStillCurrent = { stillCurrent() },
                    )
                    if (!stillCurrent()) return null
                    raw = recovered.liveRaw
                    if (recovered.plain != plain) {
                        plain = recovered.plain
                        raw = recovered.plain
                        parseText = recovered.styled ?: recovered.plain
                        parsed = HermesTelegramPrompt.forPane(detectPrompt(parseText, blocked, agent, version), fresh)
                    }
                } else if (parsed?.claudeExitControl != true && isClippedDialogViewport(raw, agent) &&
                    (parsed == null || parsed.terminalReview || parsed.topOffScreen)) {
                    val recovered = recoverClippedCard(client, pane, connection, raw, agent, blocked, version, ::stillCurrent)
                    if (!stillCurrent()) return null
                    if (recovered != null) {
                        return com.billmongan.herdrdroid.questions.QuestionRead(recovered.forCard(),
                            target.takeUnless { recovered.terminalReview || recovered.historyReviewOnly })
                    }
                }
                parsed = parsed?.forCard()?.takeIf { it.terminalReview || it.choices.isNotEmpty() }
                if (agent.equals("vibe", true)) {
                    if (vibeEpisode(src.serverId, fresh).running) return com.billmongan.herdrdroid.questions.QuestionRead(null, null)
                    val ep = vibeEpisode(src.serverId, fresh)
                    if (blocked && target != null && (com.billmongan.herdrdroid.herdr.isVibeSubagentWaitCard(parsed) ||
                            ep.leftSent && com.billmongan.herdrdroid.herdr.vibeSessionBrowser(plain)) &&
                        vibeRevealHidden(client, src.serverId, fresh, connection)) { if (!stillCurrent()) return null; continue }
                }
                if (claude) parsed = com.billmongan.herdrdroid.herdr.withLoggedAskReview(parsed, parseText,
                    pendingClaudeAsk(src.serverId, pane.id))?.forCard()
                reviewPreview = if (claude)
                    com.billmongan.herdrdroid.herdr.claudeReviewPreview(plain, parsed) else null
                if (parsed == null) {
                    reviewPreview?.let { return com.billmongan.herdrdroid.questions.QuestionRead(it, null) }
                    // The first read shows no dialog: confirmed none. Later, a dialog that came and went keeps being read.
                    if (n == 0) return com.billmongan.herdrdroid.questions.QuestionRead(null, null)
                    gate.decide("questions", null)
                    continue
                }
                val v = gate.decide("questions", com.billmongan.herdrdroid.herdr.questionRead(parseText, parsed, agent, version, blocked))
                if (v.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD) {
                    rememberCard(src.serverId, fresh, parsed, plain)
                    return com.billmongan.herdrdroid.questions.QuestionRead(parsed, target.takeUnless { parsed.historyReviewOnly })
                }
            }
            reviewPreview?.let { com.billmongan.herdrdroid.questions.QuestionRead(it, null) }
                ?: com.billmongan.herdrdroid.questions.QuestionRead(null, null, timedOut = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal val questionsFeed by lazy { com.billmongan.herdrdroid.questions.QuestionsFeed(
        viewModelScope,
        sources = ::questionSources,
        read = ::readQuestionSource,
        inFlight = { answerInFlight(it.serverId, it.pane.id) },
        onPublished = { previous, next ->
            invalidateQuestionsCarry(previous, next)
            refreshWaitingSummaryAndTile()
        },
    ) }

    /**
     * 2.2.8: why a Questions-view answer through [target] was refused, said plainly when the reason is
     * that another agent or session is in the pane now (the target's occupant no longer there); else [message].
     */
    internal fun questionsRefusal(target: CardTarget?, message: String): String {
        // Only a refusal before anything was sent is restated: a "may have been sent" stays exactly as it is.
        if (!message.startsWith("Not sent.") && message != CURRENT_CARD_NOTE) return message
        val now = target?.let { questionsCardTarget(it.pane.id, it.server) }
        return if (target != null && now != null && !now.pane.sameCardOccupant(target.pane)) OCCUPANT_REFUSAL else message
    }

    /**
     * The drawer's Questions badge: each pane needing you is one open question, or the questions the
     * view lists, when more (approvals it found on panes herdr calls working). The view's list is
     * forgotten when it is hidden.
     */
    fun openQuestionCount(): Int = maxOf(sessions().count { !it.pane.isProbe && it.status == Status.NEEDS_YOU },
        visibleQuestions().count { it.state != com.billmongan.herdrdroid.questions.EntryState.ANSWERED }) +
        hermesPromptCards.size + additionalGatewayPrompts.size + bangCardsWaiting()

    internal fun visibleQuestions() = questionsFeed.entries.filterNot { probePane(it.source.serverId, it.source.pane.id) }

    /** 2.2.17: visible inbox rows ordered oldest-waiting first across all servers, keeping status rows. */
    internal fun visibleInboxQuestions() = com.billmongan.herdrdroid.questions.inboxOrdered(visibleQuestions())

    private var takeAllJob: Job? = null
    private var takeAllGen = 0L

    /**
     * "Take all recommended": answers each entry's recommended choice through the same per-entry path
     * [onChoice] uses, one at a time. Waits for each in-flight answer and any pending approve-all
     * confirmation before advancing; a card that changed since the sheet opened is skipped.
     */
    internal fun takeAllRecommended(entries: List<QuestionEntry>) {
        if (entries.isEmpty()) return
        val gen = ++takeAllGen
        val prev = takeAllJob
        prev?.cancel()
        takeAllJob = viewModelScope.launch {
            try {
                prev?.join()
                for (e in entries) {
                    if (gen != takeAllGen) return@launch
                    val prompt = e.prompt ?: continue
                    // The shared picker trusts the highlight (or an app-owned card); the notification's
                    // Recommended button is app-owned only, so the two can disagree on a parsed prompt.
                    val choice = recommendedChoice(prompt) ?: continue
                    val target = e.target as? CardTarget ?: continue
                    val current = questionsFeed.aggregator.entry(e.key) ?: continue
                    if (current.prompt != prompt || current.state != e.state) continue
                    answerChoice(e.source.pane.id, prompt, choice, target = target,
                        feedback = { s -> questionsFeed.note(e.key, questionsRefusal(target, s)) })
                    while (gen == takeAllGen && (approveAllPending != null || answerInFlight(e.source.serverId, e.source.pane.id))) delay(20)
                }
            } finally {
                questionsFeed.poke()
            }
        }
    }

    internal fun probePane(serverId: String, paneId: String): Boolean =
        (if (serverId == current?.id) pane(paneId) else fleetStates[serverId]?.panes?.singleOrNull { it.id == paneId })
            ?.isProbe == true

    /** The Questions view is on screen (and the app in front): reads run, and the watched servers are read as often as with the drawer out. */
    internal fun questionsShown() {
        questionsFeed.show()
        tuneFleet()
        fleet?.poke()
    }

    internal fun questionsHidden() {
        takeAllGen++; takeAllJob?.cancel(); takeAllJob = null
        if (approveAllPending?.inQuestions == true) cancelApproveAll()
        questionsVisit++
        if (carriedAnswer?.target?.questionsVisit?.let { it >= 0 } == true) carriedAnswer = null
        summaryOrigins.clear()
        questionsFeed.hide()
        refreshWaitingSummaryAndTile()
        tuneFleet()
    }

    /** The pause between voice's confirmation reads of a card (2.2.2). */
    internal val VOICE_CONFIRM_PAUSE_MS = 300L

    /** The server's own client is connected: the open server's link, or the watcher's last look at a watched one. */
    internal fun serverLive(serverId: String): Boolean = if (serverId == current?.id) link == Link.CONNECTED && herdr != null
        else fleet?.herdr(serverId)?.connectionIdentity != null && fleetStates[serverId]?.let { it.error == null } == true

    /** A pane read after an answer: the open server's through the chat read, another's through the Questions list. */
    private suspend fun readAfter(server: String?, paneId: String) {
        if (server == null || server == current?.id) readPane(paneId)
        else { fleet?.pokeServer(server); questionsFeed.reread("$server|$paneId") }
    }

    /** The pane [paneId] on [serverId]: the open server's live list, or the watcher's. */
    internal fun paneOn(serverId: String?, paneId: String): Pane? =
        if (serverId == null || serverId == current?.id) pane(paneId)
        else fleetStates[serverId]?.takeIf { it.error == null }?.panes?.singleOrNull { it.id == paneId }

    private fun beginAnswer(key: Pair<String, String>): Boolean {
        if (key in answeringCards) return false
        answeringCards = answeringCards + key
        return true
    }

    internal data class CardTarget(val client: Herdr, val connection: Any, val server: String, val visit: Long, val pane: Pane,
        /** 2.2.8: the Questions view's visit a target made there belongs to; -1 for the open pane's own card. */
        val questionsVisit: Long = -1L,
        /** 2.2.20: a held answer's target ([HeldAnswer]): bound to its server, connection and occupant, not to the open screen. */
        val held: Boolean = false,
    )

    internal fun cardTarget(paneId: String): CardTarget? {
        if ((screen as? Screen.Agent)?.paneId != paneId || locked || link != Link.CONNECTED) return null
        val client = herdr ?: return null
        return CardTarget(client, client.connectionIdentity ?: return null, current?.id ?: return null,
            paneVisit, pane(paneId) ?: return null)
    }

    // 2.2.8: a card answered from the Questions view is current only while that view stays open.
    internal fun CardTarget.isCurrent(h: Herdr, samePane: (Pane, Pane) -> Boolean = { a, b -> a.sameCardOccupant(b) }): Boolean =
        if (held) client === h && !locked && serverLive(server) && clientFor(server) === h && h.connectionIdentity === connection &&
            paneOn(server, pane.id)?.let { samePane(it, pane) } == true
        else client === h && (cardTarget(pane.id)?.takeIf { server == it.server }
            ?: questionsCardTarget(pane.id, server))?.let {
            it.client === client && it.connection === connection && it.server == server && it.visit == visit && it.questionsVisit == questionsVisit &&
                samePane(it.pane, pane)
        } == true

    private suspend fun CardTarget.freshAnswer(h: Herdr, shown: Prompt): Prompt? = freshAnswerGuarded(h, shown)?.first

    internal data class TallAskScanCache(
        val serverId: String,
        val paneId: String,
        val occupant: Occupant,
        val digests: Set<String>,
        val verifiedText: String?,
        val styledVerifiedText: String?,
        val record: com.billmongan.herdrdroid.herdr.TallAskScanRecord,
    )

    internal data class RecoveredTallAsk(
        val plain: String,
        val styled: String?,
        val liveRaw: String,
    )

    internal val tallAskScans = java.util.concurrent.ConcurrentHashMap<String, TallAskScanCache>()
    /**
     * 2.2.12: the occupant whose last arrow scan ended on a failed read. Its screen may be left one step
     * off, so a later automatic read does not scan it again (that would send more keys on a link that
     * just failed); the explicit "Read the whole question" retry still does.
     */
    private val tallAskScanReadFailed = java.util.concurrent.ConcurrentHashMap<String, Occupant>()
    private val scanningTallAsk: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Bumped when any tall-Ask arrow scan starts and again when it ends, so terminal frames from around a scan are stale. */
    @Volatile private var tallScanEpoch = 0L
    private val tallScanEpochOfFrame = java.util.Collections.synchronizedMap(java.util.WeakHashMap<TerminalFrame, Long>())
    private var scanningTallAskKey by mutableStateOf<String?>(null)
    private var questionRescanNotes by mutableStateOf<Map<String, String>>(emptyMap())

    fun isScanningTallAsk(serverId: String?, paneId: String): Boolean =
        serverId != null && scanningTallAskKey == "$serverId|$paneId"

    fun questionRescanNote(serverId: String?, paneId: String): String? =
        serverId?.let { questionRescanNotes["$it|$paneId"] }

    private fun recordRescanNote(key: String, msg: String, toQuestions: Boolean, toFlash: Boolean) {
        questionRescanNotes = questionRescanNotes + (key to msg)
        if (toQuestions) questionsFeed.note(key, msg)
        if (toFlash) flash(msg)
    }

    /**
     * 2.2.13: the Questions list runs the guarded arrow scan by itself (the Read the whole question button is
     * gone) for a clipped Claude Ask, only when it is safe: the list is on screen, the entry is bound to the
     * open server's pane with the same occupant, and the pane waits on you. [recoverTallClaudeAsk] adds the
     * rest (idle, no draft or answer in flight, the exclusive Ask screen, no earlier failed scan for this
     * occupant, no other scan or write on the pane), so a failed scan is never repeated.
     */
    internal fun questionsArrowScanAllowed(target: CardTarget?, currentServer: Boolean, blocked: Boolean): Boolean =
        target != null && currentServer && blocked && foreground && !locked && screen == Screen.Questions

    internal suspend fun scanTallClaudeAskNow(serverId: String, paneId: String, target: CardTarget? = null): Boolean {
        val key = "$serverId|$paneId"
        questionRescanNotes = questionRescanNotes - key
        val onOpenPane = current?.id == serverId && (screen as? Screen.Agent)?.paneId == paneId
        val onQuestions = screen == Screen.Questions
        fun fail(): Boolean {
            recordRescanNote(key, QUESTION_RESCAN_FAILED, toQuestions = onQuestions, toFlash = onOpenPane)
            return false
        }
        fun ok(): Boolean {
            recordRescanNote(key, QUESTION_RESCAN_OK, toQuestions = onQuestions, toFlash = onOpenPane)
            return true
        }
        fun promptReadableWhole(prompt: Prompt?): Boolean =
            prompt != null && !prompt.unreadQuestion && !prompt.topOffScreen && !prompt.clipped &&
                (!prompt.terminalReview || prompt.rebuiltTallDialog)

        if (!foreground || locked || probePane(serverId, paneId) || answerInFlight(serverId, paneId)) return fail()
        val t = target ?: cardTarget(paneId) ?: questionsCardTarget(paneId, serverId)
        val h: Herdr
        val connection: Any
        val pane: Pane
        val stillCurrent: () -> Boolean
        val focusOk = { if (onOpenPane) (screen as? Screen.Agent)?.paneId == paneId else (screen == Screen.Questions || (screen as? Screen.Agent)?.paneId == paneId) }
        if (t != null) {
            if (t.server != serverId || !t.isCurrent(t.client)) return fail()
            h = t.client
            connection = t.connection
            pane = t.pane
            stillCurrent = { !locked && foreground && t.isCurrent(h) && h.connectionIdentity === connection && focusOk() }
        } else {
            val session = sessions().firstOrNull { it.server.id == serverId && it.pane.id == paneId } ?: return fail()
            val client = clientFor(serverId) ?: return fail()
            val conn = client.connectionIdentity ?: return fail()
            h = client
            connection = conn
            pane = session.pane
            stillCurrent = { !locked && foreground && clientFor(serverId) === h && h.connectionIdentity === connection && focusOk() }
        }
        scanningTallAskKey = key
        return try {
            if (pane.agent.equals("claude", true) && h.backend == Backend.TUI) {
                val paneNow = h.cardPane(pane.id, connection)
                if (paneNow != null && paneNow.sameCardOccupant(pane) && paneNow.scrollOffset == 0 && !paneNow.isProbe &&
                    com.billmongan.herdrdroid.herdr.hasStableOccupant(paneNow)
                ) {
                    val liveViewport = h.readStyledViewport(paneNow.id, connection, timeoutSeconds = 3)
                    if (!stillCurrent()) return fail()
                    val afterRead = h.cardPane(paneNow.id, connection) ?: return fail()
                    if (!afterRead.sameCardOccupant(paneNow) || afterRead.scrollOffset != 0) return fail()
                    if (com.billmongan.herdrdroid.herdr.claudeClippedAskReview(liveViewport) != null) {
                        if (t == null || afterRead.status == Status.WORKING || afterRead.backgroundBusy ||
                            !tallAskScanClear(serverId, paneNow.id, liveViewport, requireClipped = true)
                        ) {
                            return fail()
                        }
                        tallAskScans.remove(key)
                        val plain = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(
                            com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(liveViewport),
                        )
                        val recovered = recoverTallClaudeAsk(
                            h = h,
                            connection = connection,
                            serverId = serverId,
                            pane = afterRead,
                            liveViewport = liveViewport,
                            shownText = plain,
                            blocked = afterRead.status == Status.NEEDS_YOU,
                            version = versionFor(serverId, paneNow.agent),
                            allowArrowScan = true,
                            forceRetry = true,
                            stillCurrent = stillCurrent,
                        )
                        if (!com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(recovered.plain)) return fail()
                        if (onOpenPane) {
                            questionConfirm.forget(key)
                            readPane(paneId, forceLive = true)
                            readPane(paneId, forceLive = true)
                        }
                        if (onQuestions) {
                            questionsFeed.reread(key)
                            questionsFeed.refreshNow()
                        }
                        return ok()
                    }
                }
            }

            tallAskScans.remove(key)
            if (onOpenPane) {
                clippedCardRead = null
                styledCardRead = null
                questionConfirm.forget(key)
                readPane(paneId, forceLive = true)
                readPane(paneId, forceLive = true)
                val agentName = (pane(paneId) ?: pane).agentName
                val rebuilt = questionCardFor(paneId, cardParse(paneId, paneText), agentName, paneText)
                if (promptReadableWhole(rebuilt)) ok() else fail()
            } else {
                questionsFeed.reread(key)
                questionsFeed.refreshNow()
                val rebuilt = questionsFeed.entries.firstOrNull { it.key == key }?.prompt
                if (promptReadableWhole(rebuilt)) ok() else fail()
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // 2.2.12 crash fix: a read that timed out or a dropped link is a failed rescan, said as such,
            // never an exception out of the tap's coroutine.
            com.billmongan.herdrdroid.diag.DiagLog.log("tall-scan", "$paneId: rescan read failed: ${e.javaClass.simpleName}" +
                ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
            fail()
        } finally {
            if (scanningTallAskKey == key) scanningTallAskKey = null
            questionsFeed.reread(key)
        }
    }

    fun scanTallClaudeAskForPane(paneId: String) {
        val sid = current?.id ?: return
        viewModelScope.launch {
            scanTallClaudeAskNow(sid, paneId)
            questionsFeed.poke()
        }
    }

    fun scanTallClaudeAskForQuestion(entry: com.billmongan.herdrdroid.questions.QuestionEntry) {
        viewModelScope.launch {
            scanTallClaudeAskNow(entry.source.serverId, entry.source.pane.id, questionTargetFor(entry.source))
            questionsFeed.poke()
        }
    }

    private fun tallAskScanClear(serverId: String, paneId: String, raw: String, requireClipped: Boolean): Boolean =
        foreground && !locked &&
            promptLaneClear(serverId, paneId) &&
            composerDrafts[draftKey(serverId, paneId)].isNullOrEmpty() &&
            draftsInFlight[draftKey(serverId, paneId)].isNullOrEmpty() &&
            crossServerCards.none { it.source.server == serverId && it.source.pane.id == paneId } &&
            com.billmongan.herdrdroid.herdr.isExclusiveClaudeAskScreen(raw, requireClipped = requireClipped)

    internal fun tallAskCardGuard(guardOcc: String?, expectedRaw: String): CardGuard? {
        val occDigest = guardOcc?.takeIf { it.isNotBlank() } ?: return null
        val screenDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(expectedRaw, "claude")
        if (screenDigest.isBlank() || screenDigest.all { it == '0' }) return null
        return CardGuard(occDigest, screenDigest)
    }

    internal fun lastTallAskScan(paneId: String): com.billmongan.herdrdroid.herdr.TallAskScanRecord? =
        (current?.id?.let { tallAskScans["$it|$paneId"] }
            ?: tallAskScans.values.firstOrNull { it.paneId == paneId })?.record

    internal fun cachedTallClaudeAsk(serverId: String?, pane: Pane?, liveViewport: String?): Pair<String, String?>? {
        if (serverId == null || pane == null || liveViewport == null || !pane.agent.equals("claude", true) ||
            pane.scrollOffset != 0 || !com.billmongan.herdrdroid.herdr.hasStableOccupant(pane)) return null
        val digest = com.billmongan.herdrdroid.herdr.cardScreenDigest(liveViewport, "claude")
        val occ = Occupant.of(pane)
        return tallAskScans["$serverId|${pane.id}"]
            ?.takeIf { it.occupant == occ && digest in it.digests }
            ?.let { cached -> cached.verifiedText?.let { it to cached.styledVerifiedText } }
    }

    /**
     * 2.2.12 crash fix: one remote read of the tall Claude Ask recovery or rescan. A read that fails (a
     * timeout is exit -2, or the link dropped or changed) gives null, so the caller stops as it would for
     * a read that proves nothing; only cancellation goes on up. The next ordinary read sees a lost link.
     */
    private suspend fun <T> tallScanRead(what: String, onFail: () -> Unit = {}, read: suspend () -> T): T? = try {
        read()
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        onFail()
        com.billmongan.herdrdroid.diag.DiagLog.log("tall-scan", "$what read failed: ${e.javaClass.simpleName}" +
            ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
        null
    }

    internal suspend fun recoverTallClaudeAsk(
        h: Herdr,
        connection: Any,
        serverId: String,
        pane: Pane,
        liveViewport: String,
        shownText: String,
        blocked: Boolean,
        version: String?,
        allowArrowScan: Boolean,
        forceRetry: Boolean = false,
        stillCurrent: () -> Boolean,
        navStillCurrent: () -> Boolean = stillCurrent,
    ): RecoveredTallAsk {
        // 2.2.19: the log gives the whole question, so no history read and no arrow scan.
        if (com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.card(liveViewport, pendingClaudeAsk(serverId, pane.id)) != null)
            return RecoveredTallAsk(shownText, null, liveViewport)
        val cacheKey = "$serverId|${pane.id}"
        val occ = Occupant.of(pane)
        val initialDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(liveViewport, "claude")
        // 2.2.12 crash fix: every remote read in the recovery is guarded. A history read that fails (a
        // timeout, a dropped link) is not the same as no more history: the shown text stays a review card
        // and no arrow scan starts, so no key goes out on a link that just failed. A failed check read
        // means not proven; a failed scan read aborts the scan through its own restore-or-abort path.
        var historyReadFailed = false
        val completed = com.billmongan.herdrdroid.herdr.completeTallDialogStyled(liveViewport, blocked, version, ask = pendingClaudeAsk(serverId, pane.id), tool = pendingClaudeToolUse(serverId, pane.id)) { n ->
            if (!stillCurrent()) null
            else try {
                h.readCardHistory(pane.id, n, connection)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                historyReadFailed = true
                com.billmongan.herdrdroid.diag.DiagLog.log("tall-scan", "${pane.id}: history read failed: ${e.javaClass.simpleName}" +
                    ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
                null
            }
        } ?: if (historyReadFailed || !stillCurrent()) null else completeFromSubagentLog(serverId, pane.id, liveViewport, blocked, version)
        if (historyReadFailed) return RecoveredTallAsk(shownText, null, liveViewport)
        if (completed != null && com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(completed.plain)) {
            val stillLive = stillCurrent() &&
                com.billmongan.herdrdroid.herdr.hasStableOccupant(pane) &&
                tallScanRead("verify") {
                    val paneNowCheck = h.cardPane(pane.id, connection) ?: return@tallScanRead false
                    paneNowCheck.scrollOffset == 0 && paneNowCheck.sameCardOccupant(pane) &&
                        h.readStyledViewport(pane.id, connection, timeoutSeconds = 3) == liveViewport &&
                        stillCurrent()
                } == true
            if (!stillLive) return RecoveredTallAsk(shownText, null, liveViewport)
            val record = com.billmongan.herdrdroid.herdr.TallAskScanRecord(
                source = com.billmongan.herdrdroid.herdr.TallAskScanSource.HISTORY,
                steps = emptyList(),
                framesScanned = 1,
                restoredVerified = true,
                outcome = "recovered",
            )
            tallAskScans[cacheKey] = TallAskScanCache(serverId, pane.id, occ, setOf(initialDigest), completed.plain, completed.styled, record)
            com.billmongan.herdrdroid.diag.DiagLog.log("tall-scan", "${pane.id}: source=history outcome=recovered")
            return RecoveredTallAsk(completed.plain, completed.styled, liveViewport)
        }

        val fallbackPlain = completed?.plain ?: shownText
        if (!allowArrowScan || !foreground || locked || h.backend != Backend.TUI || pane.isProbe ||
            !com.billmongan.herdrdroid.herdr.hasStableOccupant(pane) || pane.scrollOffset != 0 ||
            pane.status == Status.WORKING || pane.backgroundBusy ||
            answerInFlight(serverId, pane.id) ||
            !tallAskScanClear(serverId, pane.id, liveViewport, requireClipped = true)
        ) {
            return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        }

        tallAskScans[cacheKey]?.takeIf { it.occupant == occ && initialDigest in it.digests }?.let { cached ->
            if (!forceRetry || cached.verifiedText != null) {
                return RecoveredTallAsk(cached.verifiedText ?: fallbackPlain, cached.styledVerifiedText, liveViewport)
            }
        }
        if (!forceRetry && tallAskScanReadFailed[cacheKey] == occ) return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        val dispatchKey = serverId to pane.id
        val closeEpoch = writeGate.epoch(dispatchKey)
        if (writeGate.isClosing(dispatchKey)) return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        val releaseDispatch = paneDispatch.tryAcquire(dispatchKey)
            ?: return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        if (!scanningTallAsk.add(cacheKey)) {
            releaseDispatch()
            return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        }
        scanningTallAskKey = cacheKey
        tallScanEpoch++
        return try {
            // 2.2.13 (codex rereview2 BLOCK 1): once the first arrow is out, the Ask's focus is no longer the
            // user's. Leaving Questions or opening the terminal must not strand it, so from then on the scan
            // (and its bounded restore, max 12 steps) is judged by navStillCurrent, which ignores the screen,
            // and runs NonCancellable. Pane, occupant, lock, write-gate and connection guards still apply.
            var arrowSent = false
            fun scanStillAllowed(): Boolean =
                (if (arrowSent) navStillCurrent() else stillCurrent()) &&
                    foreground && !locked &&
                    h.backend == Backend.TUI &&
                    h.connectionIdentity === connection &&
                    !writeGate.isClosing(dispatchKey) &&
                    writeGate.epoch(dispatchKey) == closeEpoch

            fun canSendArrow(expectedRaw: String): Boolean =
                scanStillAllowed() &&
                    tallAskScanClear(serverId, pane.id, expectedRaw, requireClipped = false)

            if (!scanStillAllowed() ||
                !tallAskScanClear(serverId, pane.id, liveViewport, requireClipped = true)
            ) {
                return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
            }
            var scanReadFailed = false
            val failed = { scanReadFailed = true }
            val result = withContext(kotlinx.coroutines.NonCancellable) { com.billmongan.herdrdroid.herdr.scanTallClaudeAsk(
                initialRaw = liveViewport,
                blocked = blocked,
                version = version,
                readFrame = read@{
                    if (!scanStillAllowed()) return@read null
                    val paneNowCheck = tallScanRead("frame pane", failed) { h.cardPane(pane.id, connection) } ?: return@read null
                    val occupantOk = paneNowCheck.sameCardOccupant(pane) &&
                        paneNowCheck.status != Status.WORKING && !paneNowCheck.backgroundBusy
                    val scrollOffset = paneNowCheck.scrollOffset ?: -1
                    if (!occupantOk || scrollOffset != 0 || !scanStillAllowed()) {
                        return@read com.billmongan.herdrdroid.herdr.TallAskScanFrame("", occupantOk = false, scrollOffset = scrollOffset)
                    }
                    val frameRaw = tallScanRead("frame", failed) { h.readStyledViewport(pane.id, connection, timeoutSeconds = 3) }
                        ?: return@read null
                    com.billmongan.herdrdroid.herdr.TallAskScanFrame(frameRaw, occupantOk = scanStillAllowed(), scrollOffset = 0)
                },
                sendArrow = send@{ arrow, expectedRaw ->
                    if (!canSendArrow(expectedRaw)) return@send false
                    val (paneNowCheck, guardOcc) = tallScanRead("arrow pane", failed) { h.cardPaneGuarded(pane.id, connection) } ?: return@send false
                    if (!canSendArrow(expectedRaw) ||
                        !paneNowCheck.sameCardOccupant(pane) || paneNowCheck.scrollOffset != 0 ||
                        paneNowCheck.status == Status.WORKING || paneNowCheck.backgroundBusy
                    ) return@send false
                    val guard = tallAskCardGuard(guardOcc, expectedRaw) ?: return@send false
                    val permit = writeGate.open(
                        dispatchKey,
                        WritePermit { canSendArrow(expectedRaw) },
                    ) ?: return@send false
                    try {
                        arrowSent = true
                        h.sendCardInput(
                            pane.id,
                            CardInput.Keys(listOf(arrow.key)),
                            guard,
                            connection,
                            permit,
                        )
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    } finally {
                        writeGate.finish(dispatchKey, permit)
                    }
                },
            ) }
            com.billmongan.herdrdroid.diag.DiagLog.log(
                "tall-scan",
                "${pane.id}: source=${result.record.source} steps=${result.record.steps.joinToString(",")} " +
                    "frames=${result.record.framesScanned} restored=${result.record.restoredVerified} " +
                    "finalFocus=${result.record.finalFocus ?: "unknown"} " +
                    "outcome=${result.record.outcome}${result.record.reason?.let { " reason=$it" } ?: ""}",
            )
            if (scanReadFailed) tallAskScanReadFailed[cacheKey] = occ else tallAskScanReadFailed.remove(cacheKey)
            val restoredDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(result.restoredLiveRaw, "claude")
            tallAskScans[cacheKey] = TallAskScanCache(
                serverId = serverId,
                paneId = pane.id,
                occupant = occ,
                digests = setOf(initialDigest, restoredDigest),
                verifiedText = result.verifiedText,
                styledVerifiedText = result.styledVerifiedText,
                record = result.record,
            )
            RecoveredTallAsk(result.verifiedText ?: fallbackPlain, result.styledVerifiedText ?: completed?.styled, result.restoredLiveRaw)
        } finally {
            if (scanningTallAskKey == cacheKey) scanningTallAskKey = null
            scanningTallAsk.remove(cacheKey)
            tallScanEpoch++
            if (paintedTerminal?.source?.pane?.id == pane.id) paintedTerminal = null
            releaseDispatch()
        }
    }

    /**
     * 2.2.15: the AskUserQuestion call still waiting for its answer in the Claude log the chat last read for
     * [paneId] (the open pane's chat, or the kept chat of another pane), or null. Only ever used to draw the
     * part of a tall dialog above the screen, after the screen itself proves it is the same question
     * ([com.billmongan.herdrdroid.herdr.claudeAskLogHistory]).
     */
    internal fun pendingClaudeAsk(serverId: String?, paneId: String): com.billmongan.herdrdroid.herdr.LoggedAsk? {
        val items = if (serverId == current?.id && transcriptPane == paneId) transcriptItems
            else transcriptCache["$serverId|$paneId"]?.items ?: return null
        val call = items.lastOrNull { it is com.billmongan.herdrdroid.transcript.ToolItem && it.name == "AskUserQuestion" }
            as? com.billmongan.herdrdroid.transcript.ToolItem ?: return null
        if (call.state != com.billmongan.herdrdroid.transcript.ToolState.RUNNING) return null
        return com.billmongan.herdrdroid.herdr.LoggedAsk.parse(call.input)
    }

    /** The tool call the agent's log has open on [paneId], if the app has read that far. */
    internal fun runningCall(serverId: String, paneId: String): String? {
        val items = if (serverId == current?.id && transcriptPane == paneId) transcriptItems else transcriptCache["$serverId|$paneId"]?.items
        return items?.lastOrNull { it is com.billmongan.herdrdroid.transcript.ToolItem && it.state == com.billmongan.herdrdroid.transcript.ToolState.RUNNING }
            ?.let { (it as com.billmongan.herdrdroid.transcript.ToolItem).id }
    }
    /**
     * The whole of the question the live [screen] shows a part of, from the pane's log as the chat last read it
     * (2.2.20). To read only. A null [screen] means the pane's latest one from [paneReader]. Only the
     * rows of the visible screen prove a question: one above them may be answered already.
     */
    internal fun wholeQuestionFor(serverId: String?, paneId: String, screen: String?): com.billmongan.herdrdroid.herdr.LoggedQuestion? {
        val items = if (serverId == current?.id && transcriptPane == paneId) transcriptItems
            else transcriptCache["$serverId|$paneId"]?.items ?: return null
        val at = items.indexOfLast { it is com.billmongan.herdrdroid.transcript.ToolItem && com.billmongan.herdrdroid.herdr.loggedAskOf(it.input) != null }
        val call = items.getOrNull(at) as? com.billmongan.herdrdroid.transcript.ToolItem ?: return null
        // Codex logs a result for its asking call before the answer; your next message ends it.
        val open = call.state == com.billmongan.herdrdroid.transcript.ToolState.RUNNING ||
            call.name.endsWith("_async") && items.drop(at + 1).none { it is com.billmongan.herdrdroid.transcript.UserItem }
        val ask = com.billmongan.herdrdroid.herdr.loggedAskOf(call.input)?.takeIf { open } ?: return null
        if (serverId != current?.id) return null
        val provingRows = if (screen == null) heldScreen(paneId) ?: return null
            else screenHeight(serverId ?: return null, paneId)?.let { screen.trimEnd().lines().takeLast(it).joinToString("\n") } ?: screen
        return com.billmongan.herdrdroid.herdr.wholeQuestion(provingRows, ask)
    }

    private fun pendingClaudeToolUse(serverId: String?, paneId: String): com.billmongan.herdrdroid.herdr.LoggedToolUse? {
        val items = if (serverId == current?.id && transcriptPane == paneId) transcriptItems
            else transcriptCache["$serverId|$paneId"]?.items ?: return null
        val call = items.lastOrNull { it is com.billmongan.herdrdroid.transcript.ToolItem && it.state == com.billmongan.herdrdroid.transcript.ToolState.RUNNING && it.name != "AskUserQuestion" }
            as? com.billmongan.herdrdroid.transcript.ToolItem ?: return null
        return com.billmongan.herdrdroid.herdr.LoggedToolUse.fromToolItem(call.name, call.input, call.diff?.old, call.diff?.new, call.patch)
    }

    /** Reconstruct the exact live Claude menu again without sending against a scrollback frame. */
    private suspend fun CardTarget.recoverClaudeAsk(h: Herdr, raw: String, blocked: Boolean): String? {
        if (!com.billmongan.herdrdroid.herdr.hasStableOccupant(pane)) return null
        val digest = com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, "claude")
        val occ = Occupant.of(pane)
        tallAskScans["$server|${pane.id}"]?.takeIf { it.occupant == occ && digest in it.digests }?.let { cached ->
            return cached.styledVerifiedText ?: cached.verifiedText
        }
        val rebuilt = com.billmongan.herdrdroid.herdr.completeTallDialogStyled(raw, blocked, versionFor(server, pane.agent), ask = pendingClaudeAsk(server, pane.id), tool = pendingClaudeToolUse(server, pane.id)) { n ->
            if (isCurrent(h)) h.readCardHistory(pane.id, n, connection) else null
        } ?: return null
        if (!com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(rebuilt.plain) ||
            !isCurrent(h) || h.readStyledViewport(pane.id, connection) != raw ||
            h.cardPane(pane.id, connection)?.sameCardOccupant(pane) != true || !isCurrent(h)) return null
        return rebuilt.styled ?: rebuilt.plain
    }

    /**
     * [freshAnswer] with the guard its keys are sent under (2.2.7, Bill: "check right before
     * send"): the occupant and screen digests of the very reads the card was checked against.
     * The guard is null on herdr-core, which has no such reads.
     */
    private suspend fun CardTarget.freshAnswerGuarded(h: Herdr, shown: Prompt,
        /** Whether the fresh card is still the one shown; the dialog's own rule for Oh My Pi's Submit steps. */
        /** 2.2.13: told when the fresh read shows no dialog at all (answered elsewhere). */
        onGone: () -> Unit = {},
        onViewport: (String) -> Unit = {},
        fits: (Prompt, Prompt) -> Boolean = ::cardAnswerStillFits,
        /** 2.2.18: told when another agent or session is in the pane now. */
        onOccupant: () -> Unit = {},
    ): Pair<Prompt, CardGuard?>? {
        if (shown.terminalReview || shown.historyReviewOnly || !isCurrent(h) ||
            shown.guardedShortcutApproval && (h.backend != Backend.TUI || !hasStableOccupant(pane))) return null
        val guardedChoice = shown.guardedShortcutApproval || shown.hermesClarify || shown.openCodeQuestionFrame != null || shown.codexQuestion
        if (guardedChoice && (!foreground || h.backend != Backend.TUI || pane.scrollOffset != 0 ||
                !com.billmongan.herdrdroid.herdr.hasStableOccupant(pane))) return null
        val read = h.cardRead(pane.id, connection) ?: return null
        val currentPane = read.pane
        val occupant = read.occupant
        if (!pane.sameCardOccupant(currentPane)) { onOccupant(); return null }
        if (!isCurrent(h)) return null
        // The last read here; the keys then go with a check of this same read on the computer
        // ([Herdr.sendCardInput]), which types nothing if the pane or its screen changed since.
        if ((isOpenCode(pane.agent) || shown.recoveredClaudeAsk || shown.recoveredClippedApproval || shown.claudeExitControl ||
                (shown.clipped && pane.agent.equals("grok", true))) && currentPane.scrollOffset != 0) return null
        // Muse's quota warning shows its highlight only in colour (2.1.0): read with styles to find it.
        val raw = read.viewport ?: h.readStyledViewport(pane.id, connection)
        val text = when {
            isOpenCode(pane.agent) || shown.museQuota || shown.vibeRelease -> raw
            // 2.2.14: Vibe shows its highlighted row only by reverse video; keep the styles to find it.
            pane.agent.equals("vibe", true) -> com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(raw)
            pane.agent.equals("claude", true) -> com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(raw)
            else -> com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw))
        }.takeUnless { it.isBlank() } ?: return null
        if (!isCurrent(h) || guardedChoice && !foreground) return null
        val live = if (pane.agent == "pi" && h.backend == Backend.TUI) {
            // pi's live select first (any status); a blocked pi pane's other questions (a numbered or y/n
            // prompt, an approval box) are read as detectPrompt reads them for its card.
            activePiQuestion(text, versionFor(server, pane.agent)) ?: if (currentPane.status == Status.NEEDS_YOU)
                detectPrompt(text, true, currentPane.agent, versionFor(server, pane.agent)) else null
        } else if (shown.recoveredClaudeAsk) {
            val blocked = currentPane.status == Status.NEEDS_YOU
            val recovered = recoverClaudeAsk(h, raw, blocked) ?: return null
            if (!foreground || occupant == null) return null
            detectPrompt(recovered, blocked, currentPane.agent, versionFor(server, pane.agent))
        } else if (shown.recoveredClippedApproval) {
            if (occupant == null || !foreground) return null
            val blocked = currentPane.status == Status.NEEDS_YOU
            val recovered = com.billmongan.herdrdroid.herdr.completeClippedDialog(raw, blocked, currentPane.agent, versionFor(server, pane.agent)) { n ->
                if (isCurrent(h)) h.readCardHistory(pane.id, n, connection) else null
            }
            if (recovered == raw || !isCurrent(h) || h.readStyledViewport(pane.id, connection) != raw || !isCurrent(h)) return null
            detectPrompt(recovered, blocked, currentPane.agent, versionFor(server, pane.agent))?.takeIf { it.recoveredClippedApproval }
        } else {
            val detected = detectPrompt(text, currentPane.status == Status.NEEDS_YOU, currentPane.agent, versionFor(server, pane.agent))
            val evaluated = if (currentPane.agent.equals("claude", true)) {
                com.billmongan.herdrdroid.herdr.withLoggedAskReview(detected, text, pendingClaudeAsk(server, pane.id)) ?: detected
            } else detected
            evaluated ?: if (currentPane.status == Status.NEEDS_YOU &&
                (shown.topOffScreen || shown.rebuiltTallDialog) &&
                !shown.recoveredClaudeAsk && !shown.recoveredClippedApproval) {
                com.billmongan.herdrdroid.herdr.clippedDialogReview(text, currentPane.agent)
            } else null
        }
        if (live == null) onGone()
        // The guard always uses the live viewport the computer can verify.
        val guard = occupant?.let { CardGuard(it,
            if (shown.recoveredClippedApproval || shown.openCodeForm || shown.claudeWriteIn != null ||
                shown.topOffScreen || shown.rebuiltTallDialog)
                com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, currentPane.agent)
            else com.billmongan.herdrdroid.herdr.cardGuardScreen(raw, live, currentPane.agent)) }
        return live?.takeIf { !it.terminalReview && !it.historyReviewOnly && fits(shown, it) }?.let {
            // 2.2.20: an answer that waited goes only to the question it was given to, not to a later one with the same words.
            // And never to one the agent asks for another tool call.
            val call = runningCall(server, pane.id)
            if (answerAttempt.get()?.of?.call.let { was -> was != null && call != null && was != call }) throw AskIsNew()
            answerAttempt.get()?.let { t -> t.toProve?.let { a ->
                val above = com.billmongan.herdrdroid.herdr.rowsAboveAsk(h.readCardHistory(pane.id, 200, connection) ?: raw, it)
                if (!com.billmongan.herdrdroid.herdr.sameAskInstance(a.above, above)) throw AskIsNew()
                t.toProve = null
            } }
            onViewport(raw)
            it to guard
        }
    }

    /**
     * 2.2.18 (Bill: "I can't always respond to question cards"): [freshAnswerGuarded], read once more when the
     * first fresh read doesn't fit the card (a read taken mid-redraw, or with no dialog at all), so a tap is not
     * lost to one unlucky read. The second read gets every check the first did; keys still go only when a read
     * fits the question the card shows. [onGone] is told only when the last read found no dialog; no second
     * read is taken when a guard prevents verification ([onUnavailable]) or the target is no longer current.
     */
    /** hd2219: how many more reads a tap takes when its fresh read can't be checked, and how far apart. */
    @Volatile internal var answerRereads = 3
    @Volatile internal var answerRereadMs = 250L

    private suspend fun CardTarget.freshAnswerRetried(h: Herdr, shown: Prompt,
        onGone: () -> Unit = {},
        onViewport: (String) -> Unit = {},
        fits: (Prompt, Prompt) -> Boolean = ::cardAnswerStillFits,
        onOccupant: () -> Unit = {},
        onUnavailable: () -> Unit = {},
    ): Pair<Prompt, CardGuard?>? {
        var gone = false
        var otherOccupant = false
        var mismatch = false
        suspend fun read() = freshAnswerGuarded(h, shown, onGone = { gone = true }, onViewport = onViewport,
            fits = { old, live -> fits(old, live).also { mismatch = !it } }, onOccupant = { otherOccupant = true })
            // Locked while it was read: the question may match, but nothing goes to it.
            ?.takeIf { !locked }
        read()?.let { return it }
        // hd2219 (Bill: "it says it can't verify the question instead it should just verify the question and send
        // automatically"): a read that could not be checked at all (blank mid-redraw, a dialog still drawing) is
        // read again too, a little later, up to [answerRereads] times. Another occupant is never read again.
        // A read that didn't fit (or found no dialog) still gets its one more read, as in 2.2.18.
        var rereads = answerRereads
        var fitReread = false
        while (!otherOccupant && !locked && isCurrent(h)) {
            if (!gone && !mismatch) {
                if (rereads-- <= 0) break
                // Off the main looper, so a tap whose screen stays unreadable ends in real time with its reason.
                withContext(Dispatchers.Default) { delay(answerRereadMs) }
                // Locked during the wait: nothing more is read or sent.
                if (locked) break
            } else {
                if (fitReread) break
                fitReread = true
            }
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: the fresh read didn't fit the card; reading once more")
            gone = false
            mismatch = false
            read()?.let { return it }
        }
        when {
            otherOccupant -> onOccupant()
            // Never "gone" while locked: that can send a kept draft to the agent's input line.
            locked -> onUnavailable()
            gone -> onGone()
            !mismatch -> onUnavailable()
        }
        return null
    }

    private val grokCardExpansion = GrokCardExpansion(
        this, paneDispatch, writeGate,
        mayRead = { foreground && !locked },
        clientFor = ::clientFor,
        isCurrent = { target, client -> target.isCurrent(client) },
        beginAnswer = ::beginAnswer,
        endAnswer = { answeringCards = answeringCards - it },
        freshGuardedAnswer = { target, client, prompt -> target.freshAnswerGuarded(client, prompt) },
        sendCheckedExpand = { client, target, prompt, guard, permit ->
            val server = target.server
            val paneId = target.pane.id
            sendCheckedCardInput(client, server, paneId, prompt, CardInput.Keys(listOf("ctrl+f")), guard,
                target.connection, permit, remembered = false)
            readAfter(server, paneId)
            if (target.questionsVisit >= 0) questionsFeed.reread("$server|$paneId")
        },
        noteLinkDown = { client, server, error ->
            if (herdr === client && server == current?.id) linkLost(error)
        },
    )

    internal fun autoExpandClippedGrok(target: CardTarget?, prompt: Prompt) = grokCardExpansion.expand(target, prompt)

    private val codexQueuedReveal = CodexQueuedReveal(this, paneDispatch, writeGate,
        mayRead = { foreground && !locked }, clientFor = ::clientFor,
        isCurrent = { target, client -> target.isCurrent(client) },
        beginAnswer = ::beginAnswer, endAnswer = { answeringCards = answeringCards - it },
        sendCheckedReveal = { client, target, prompt, guard, permit ->
            sendCheckedCardInput(client, target.server, target.pane.id, prompt,
                CardInput.Keys(listOf("shift+left")), guard, target.connection, permit, remembered = false)
            readAfter(target.server, target.pane.id)
            if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|${target.pane.id}")
        },
        noteLinkDown = { client, server, error -> if (herdr === client && server == current?.id) linkLost(error) },
        isProbe = ::probePane)

    internal fun autoOpenCodexQueued(target: CardTarget?, prompt: Prompt, screen: String) = codexQueuedReveal.reveal(target, prompt, screen)

    internal fun answerCardKey(target: CardTarget?, prompt: Prompt, key: String, label: String,
        /** 2.2.8: told why nothing was sent (the Questions view shows it on the entry). */
        feedback: ((String) -> Unit)? = null,
    ) {
        if (prompt.guardedShortcutApproval || prompt.hermesClarify && key != "ctrl+c") return
        if (prompt.codexQueued && key != "ctrl+c") { val m = com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.USAGE; flash(m); feedback?.invoke(m); return }
        // OpenCode's question dialog (2.1.2): Esc dismisses it; no other key goes in from the card.
        if (prompt.openCodeQuestionFrame != null && key != "esc") { val m = "The current answer field could not be verified. Wait for the card to refresh and try again."; flash(m); feedback?.invoke(m); return }
        if (prompt.clipped && key == "ctrl+f") {
            autoExpandClippedGrok(target, prompt)
            return
        }
        var guard: CardGuard? = null
        answerCardInput(target, prompt, label, guarded = prompt.openCodeQuestionFrame != null, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
            if (fresh.hermesTypedClarify && guard == null) return@answerCardInput false
            sendCheckedCardInput(h, t.server, t.pane.id, fresh, CardInput.Keys(listOf(key)), guard, t.connection,
                remembered = false)
            true
        }
    }

    /**
     * 2.2.7 (Bill: "implement a fallback/pure shell version for when python3 is missing ... and
     * silently auto fail over to it with a notification toast"): the servers found this app session
     * to have no python3. Their card answers go straight to the shell check; each is told once.
     */
    private val noPython3: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal fun shellCheckFallback(server: String) {
        if (!noPython3.add(server)) return
        val label = current?.takeIf { it.id == server }?.label ?: servers.firstOrNull { it.id == server }?.label ?: "this computer"
        com.billmongan.herdrdroid.diag.DiagLog.log("answer", "server=${com.billmongan.herdrdroid.diag.LinkDiag.serverTag(server)} card-check=shell reason=no-python3")
        val text = shellCheckToast(label)
        viewModelScope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(getApplication<Application>(), text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 2.2.7 (Bill: "not get stuck"): Submit on Oh My Pi's Ask dialog. Down, one step at a time,
     * each sent under the check of the read before it, until a fresh read shows the highlight on
     * Submit (the same dialog, every question answered); then Enter there. Down only moves the
     * highlight; nothing is answered or sent before Enter on Submit.
     */
    private suspend fun submitOmpAsk(h: Herdr, t: CardTarget, shown: Prompt, first: Prompt,
        firstGuard: CardGuard?): Boolean {
        val dialog = shown.ompAsk ?: return false
        // Codex's review: Submit only answers the app can tell apart on every read (no typed Other, none missing).
        if (!dialog.verifiable) return false
        // 2.2.7 (Codex's review): the same questions with the same answers as at the tap, or nothing is sent.
        fun same(a: Prompt, b: Prompt) = b.ompAsk?.questions == a.ompAsk?.questions && a.ompAsk != null && b.ompAsk != null && com.billmongan.herdrdroid.herdr.OmpAsk.sameAnswers(a.ompAsk!!, b.ompAsk!!) &&
            b.ompAsk?.allAnswered == true
        var live = first
        var guard = firstGuard
        repeat(dialog.questions.size * 12 + 4) {
            val state = live.ompAsk ?: return false
            if (!state.allAnswered) return false
            if (state.onSubmit) {
                sendCheckedCardInput(h, t.server, t.pane.id, live, CardInput.Keys(listOf("enter")), guard, t.connection, remembered = false)
                return true
            }
            sendCheckedCardInput(h, t.server, t.pane.id, live, CardInput.Keys(listOf("down")), guard, t.connection, remembered = false)
            delay(250)
            val next = t.freshAnswerGuarded(h, shown, fits = ::same) ?: run { readAfter(t.server, t.pane.id); return false }
            live = next.first
            guard = next.second
        }
        return false
    }

    /** Panes whose answer under way has its text in the box and no Enter yet (2.2.20): a refused Enter says so. */
    private val typedNoEnter = java.util.Collections.synchronizedSet(mutableSetOf<Pair<String, String>>())

    /**
     * 2.2.7 (Bill, "check right before send"): a card's answer through [Herdr.sendCardInput]. When
     * the check on the computer typed nothing, the card is no longer held as answered (a new tap on
     * the same question can go), and the error says so: [answerOnce] reports it and reads the card again.
     */
    private suspend fun sendCheckedCardInput(
        h: Herdr, server: String, paneId: String, fresh: Prompt, input: CardInput,
        guard: CardGuard?, connection: Any, permit: WritePermit? = null,
        remembered: Boolean = true,
    ) {
        if (server == current?.id && hermesUnconfirmed(paneId, keysOnly = true)) {
            flash(hermesUnconfirmedNote)
            throw HermesSessionUnconfirmed()
        }
        val attempt = answerAttempt.get()
        val wroteBefore = attempt?.wrote == true
        attempt?.writing()
        try {
            h.sendCardInput(paneId, input, guard, connection, permit, shellOnly = server in noPython3,
                onShellFallback = { shellCheckFallback(server) })
            answeredElsewhere(server, paneId)
            (server to paneId).let { if (input is CardInput.Text && !input.enter) typedNoEnter.add(it) else typedNoEnter.remove(it) }
        } catch (e: Exception) {
            // 2.2.20: only a refusal made before the keys leaves an answer that may be tried again.
            if (e is com.billmongan.herdrdroid.herdr.CardChanged || e is CardCheckFailed ||
                e is com.billmongan.herdrdroid.herdr.OccupantChanged || e is com.billmongan.herdrdroid.herdr.WriteRevoked) attempt?.wrote = wroteBefore
            if (remembered && (e is com.billmongan.herdrdroid.herdr.CardChanged || e is CardCheckFailed) &&
                answeredCards[server to paneId]?.first == fresh) answeredCards.remove(server to paneId)
            throw e
        }
    }

    /**
     * 2.2.0: each question's text as the app saw it, per dialog (server, pane, occupant and the
     * dialog's tab titles), so a pill tap back to a question is checked against what it showed.
     */
    private val pillHeadings = LinkedHashMap<List<Any?>, MutableMap<Int, String>>()

    /**
     * 2.2.0 (Bill: "let me click on the pill buttons for multi question menus to go back to prior
     * questions or forth to other questions to revise before submitting"): moves the dialog the
     * card [shown] was read from to its question [index] with the dialog's own keys
     * ([com.billmongan.herdrdroid.herdr.QuestionPills]), bound to the card's pane, server,
     * connection and occupant like an answer. Never Enter, Esc or a digit; nothing is answered or
     * submitted. Refused while the pane shows a draft, a usage screen or another dialog.
     */
    internal fun moveToQuestion(target: CardTarget?, shown: Prompt, index: Int, title: String,
        feedback: ((String) -> Unit)? = null) {
        val pills = com.billmongan.herdrdroid.herdr.QuestionPills
        fun refuse(why: String) {
            val message = "Not moved: $why. Refresh the question or open the terminal."
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${target?.pane?.id}: question pill ${index + 1} not moved: $why")
            flash(message)
            feedback?.invoke(message)
        }
        if (target != null && target.server == current?.id && hermesUnconfirmed(target.pane.id, keysOnly = true)) {
            flash(hermesUnconfirmedNote)
            feedback?.invoke(hermesUnconfirmedNote)
            return
        }
        if (target == null || !pills.tappable(target.pane.agent, shown)) { refuse("the question can't be moved from here"); return }
        val id = target.pane.id
        val onOpen = target.server == current?.id
        if (onOpen && paneDraft?.target?.pane?.id == id) { refuse("the pane has a draft"); return }
        if (onOpen && usageOverlayFor(id) != null) { refuse("a usage screen is open"); return }
        val tabs = shown.shownParts().tabs
        val dialog = listOf(target.server, id, Occupant.of(target.pane), tabs.map { it.title })
        val headings = pillHeadings.getOrPut(dialog) { mutableMapOf() }
        while (pillHeadings.size > 16) pillHeadings.remove(pillHeadings.keys.first())
        val agentName = paneOn(target.server, id)?.agentName ?: "the agent"
        com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$id: tapped question pill ${index + 1} \"${title.take(40)}\"")
        answerOnce(id, feedback, serverId = target.server) { h ->
            tallAskScans.remove("${target.server}|$id")
            var blocked = false
            var pillGuard: CardGuard? = null
            fun current() = target.isCurrent(h) && (!onOpen || paneDraft?.target?.pane?.id != id && usageOverlayFor(id) == null)
            val outcome = pills.move(
                target.pane.agent, shown, index, title, headings,
                read = read@{
                    if (!current()) return@read null
                    val (live, occupant) = h.cardPaneGuarded(id, target.connection) ?: return@read null
                    if (!current() || !target.pane.sameCardOccupant(live) || live.scrollOffset != 0) return@read null
                    blocked = live.status == Status.NEEDS_YOU
                    val raw = h.readStyledViewport(id, target.connection)
                    val plain = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw))
                    val detectedPlain = detectPrompt(plain, blocked, target.pane.agent, versionOf(id))
                    val needsClaudeRecovery = live.agent.equals("claude", true) &&
                        (shown.recoveredClaudeAsk || com.billmongan.herdrdroid.herdr.claudeClippedAskReview(plain) != null ||
                            com.billmongan.herdrdroid.herdr.claudeTallAskNeedsRecovery(plain, detectedPlain))
                    val text = if (needsClaudeRecovery) {
                        if (occupant == null || !foreground || h.backend != Backend.TUI) return@read null
                        target.recoverClaudeAsk(h, raw, blocked)
                            ?: plain.takeUnless { com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(it) }
                            ?: return@read null
                    } else if (isOpenCode(target.pane.agent) && shown.openCodeForm) {
                        if (occupant == null || !foreground || h.backend != Backend.TUI) return@read null
                        raw
                    } else plain
                    // Each pill key goes under the check of the live viewport read.
                    pillGuard = occupant?.let { CardGuard(it, com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, live.agent)) }
                    text.takeUnless { it.isBlank() || !current() }
                },
                detect = { raw ->
                    val detected = detectPrompt(raw, blocked, target.pane.agent, versionOf(id))
                    if (target.pane.agent.equals("claude", true)) {
                        com.billmongan.herdrdroid.herdr.withLoggedAskReview(detected, raw, pendingClaudeAsk(target.server, id)) ?: detected
                    } else detected
                },
                stillCurrent = ::current,
                send = { keys -> sendCheckedCardInput(h, target.server, id, shown, CardInput.Keys(keys), pillGuard, target.connection, remembered = false) },
                pause = { delay(200) },
            )
            when (outcome) {
                is com.billmongan.herdrdroid.herdr.QuestionPills.Outcome.Moved -> com.billmongan.herdrdroid.diag.DiagLog.log("answer",
                    "$id: moved to question pill ${index + 1} with ${outcome.keys.joinToString(" ") { keyName(it) }}")
                com.billmongan.herdrdroid.herdr.QuestionPills.Outcome.Already -> Unit
                is com.billmongan.herdrdroid.herdr.QuestionPills.Outcome.Refused -> refuse(outcome.why)
                com.billmongan.herdrdroid.herdr.QuestionPills.Outcome.Changed -> {
                    com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$id: question pill ${index + 1}: another question on screen; card updated")
                    cardUpdated(target.server, id)
                }
                is com.billmongan.herdrdroid.herdr.QuestionPills.Outcome.Missed -> {
                    val message = "$agentName did not show \"${title.take(30)}\". The card shows what is on screen now."
                    com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$id: sent ${outcome.keys.joinToString(" ") { keyName(it) }} " +
                        "for question pill ${index + 1}, but the screen did not show it; no more keys sent")
                    flash(message)
                    feedback?.invoke(message)
                }
            }
            readAfter(target.server, id)
            if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|$id")
        }
    }

    /** 2.2.16: step back from a clipped unanswered Submit card and verify the dialog left Submit, re-reading like [moveToQuestion]. */
    internal fun stepBackFromClippedSubmit(target: CardTarget?, shown: Prompt, feedback: ((String) -> Unit)? = null) {
        fun refuse(why: String) {
            val message = "Not moved: $why. Refresh the question or open the terminal."
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${target?.pane?.id}: submit backtrack not moved: $why")
            flash(message)
            feedback?.invoke(message)
        }
        if (target != null && target.server == current?.id && hermesUnconfirmed(target.pane.id, keysOnly = true)) {
            flash(hermesUnconfirmedNote)
            feedback?.invoke(hermesUnconfirmedNote)
            return
        }
        if (target == null || !com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(shown)) {
            refuse("the question can't be moved from here")
            return
        }
        val id = target.pane.id
        val onOpen = target.server == current?.id
        if (onOpen && paneDraft?.target?.pane?.id == id) { refuse("the pane has a draft"); return }
        if (onOpen && usageOverlayFor(id) != null) { refuse("a usage screen is open"); return }
        val agentName = paneOn(target.server, id)?.agentName ?: "the agent"
        answerOnce(id, feedback, serverId = target.server) { h ->
            tallAskScans.remove("${target.server}|$id")
            var gone = false
            val checked = target.freshAnswerGuarded(h, shown, onGone = { gone = true })
            val fresh = checked?.first
            val guard = checked?.second
            if (fresh == null || guard == null || !com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(fresh)) {
                if (!gone) { feedback?.invoke(CURRENT_CARD_NOTE); cardUpdated(target.server, id) }
                readAfter(target.server, id)
                if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|$id")
                return@answerOnce
            }
            sendCheckedCardInput(h, target.server, id, fresh, CardInput.Keys(listOf("left")), guard, target.connection, remembered = false)
            var landed = false
            repeat(4) {
                delay(200)
                if (!target.isCurrent(h) || (onOpen && (paneDraft?.target?.pane?.id == id || usageOverlayFor(id) != null))) return@repeat
                val (live, occupant) = h.cardPaneGuarded(id, target.connection) ?: return@repeat
                if (!target.pane.sameCardOccupant(live) || live.scrollOffset != 0) return@repeat
                val blockedNow = live.status == Status.NEEDS_YOU
                val raw = h.readStyledViewport(id, target.connection)
                val plain = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw))
                val detectedPlain = detectPrompt(plain, blockedNow, target.pane.agent, versionOf(id))
                val needsRecovery = live.agent.equals("claude", true) &&
                    (com.billmongan.herdrdroid.herdr.claudeClippedAskReview(plain) != null ||
                        com.billmongan.herdrdroid.herdr.claudeTallAskNeedsRecovery(plain, detectedPlain))
                val text = if (needsRecovery && occupant != null && foreground && h.backend == Backend.TUI) {
                    target.recoverClaudeAsk(h, raw, blockedNow)
                        ?: plain.takeUnless { com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(it) }
                        ?: ""
                } else plain
                if (text.isBlank()) return@repeat
                val after = detectPrompt(text, blockedNow, target.pane.agent, versionOf(id))?.let { p ->
                    if (target.pane.agent.equals("claude", true)) {
                        com.billmongan.herdrdroid.herdr.withLoggedAskReview(p, text, pendingClaudeAsk(target.server, id)) ?: p
                    } else p
                }
                if (after != null && !after.terminalReview && !com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(after)) {
                    landed = true
                    return@repeat
                }
            }
            if (!landed) {
                val message = "$agentName did not move to the previous question. The card shows what is on screen now."
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$id: sent Left from clipped Submit, but stayed on unanswered Submit")
                flash(message)
                feedback?.invoke(message)
            }
            readAfter(target.server, id)
            if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|$id")
        }
    }

    internal data class ChatAnswerDraft(val target: CardTarget?, val prompt: Prompt, val choice: Choice?, val text: String = "") {
        fun withText(text: String) = copy(text = text)
    }

    internal val chatAnswerDrafts = androidx.compose.runtime.mutableStateMapOf<Pair<String?, String>, ChatAnswerDraft>()

    internal fun chatAnswerDraft(server: String?, paneId: String) = chatAnswerDrafts[server to paneId]

    internal fun setChatAnswerDraft(server: String?, paneId: String, draft: ChatAnswerDraft?) {
        if (draft == null) chatAnswerDrafts.remove(server to paneId) else chatAnswerDrafts[server to paneId] = draft
        chatDraftMismatch?.takeIf { it.server == server && it.paneId == paneId && it.draft != draft }?.let { chatDraftMismatch = null }
    }

    /** 2.2.15: same server and pane occupant; a reconnect's new client and connection must not strand a draft. */
    internal fun sameChatAnswerDestination(old: CardTarget?, fresh: CardTarget?): Boolean =
        old != null && fresh != null && old.server == fresh.server && old.pane.sameCardOccupant(fresh.pane)

    /** One waiting retry per (server, pane): a new Send tap replaces it, never adds a second loop (agy F3). */
    internal val chatDraftRetries = mutableMapOf<Pair<String, String>, kotlinx.coroutines.Job>()

    /** The question the open pane shows now, re-read on each retry (never the one from the tap). */
    private fun liveComposerQuestion(paneId: String): Prompt? =
        if (paneTextPane != paneId || paneReadProblem != null || paneText.isEmpty()) null
        else confirmedComposerQuestion(cardParse(paneId, paneText), preview = false)

    private fun retryChatAnswerDraft(server: String, paneId: String, draft: ChatAnswerDraft, delivered: () -> Unit) {
        val key = server to paneId
        chatDraftRetries.remove(key)?.cancel()
        chatDraftRetries[key] = viewModelScope.launch {
            var attempt = 0
            try {
                while (true) {
                    delay(CHAT_DRAFT_RETRY_MS)
                    if (chatAnswerDraft(server, paneId) != draft) return@launch
                    val t = cardTarget(paneId)?.takeIf { it.server == server && foreground && !locked }
                    if (t == null || answerInFlight(paneId)) {
                        if (++attempt >= CHAT_DRAFT_RETRY_MAX) { flash(CHAT_DRAFT_STILL_WAITING); return@launch }
                        continue
                    }
                    chatDraftRetries.remove(key)
                    sendChatAnswerDraft(t, liveComposerQuestion(paneId), draft, delivered)
                    return@launch
                }
            } finally {
                if (chatDraftRetries[key] === coroutineContext[kotlinx.coroutines.Job]) chatDraftRetries.remove(key)
            }
        }
    }

    /** Set when a draft's pane now holds another agent or session: the Chat offers Send anyway or Keep draft. */
    internal data class DraftMismatch(val server: String, val paneId: String, val agent: String, val draft: ChatAnswerDraft,
        /** The occupant "Send anyway" would send to: only a real agent pane (not a probe, not a plain shell); else null. */
        val offered: Pane? = null)
    internal var chatDraftMismatch by mutableStateOf<DraftMismatch?>(null)
        private set

    fun keepChatDraft() { chatDraftMismatch = null }

    /** One tap: the draft goes to the agent now in the pane, as a fresh Send to it. */
    internal fun sendChatDraftAnyway(question: Prompt?, delivered: () -> Unit) {
        val m = chatDraftMismatch ?: return
        chatDraftMismatch = null
        val t = cardTarget(m.paneId)?.takeIf { it.server == m.server } ?: return flash(CHAT_DRAFT_STILL_WAITING)
        if (chatAnswerDraft(m.server, m.paneId) != m.draft) return flash(CHAT_DRAFT_CHANGED)
        // Only the agent named on the button, still there: a third occupant, a probe or a shell gets a fresh choice, never the draft.
        val offered = m.offered
        if (offered == null || t.pane.isProbe || t.pane.agent.isNullOrBlank() || !t.pane.sameCardOccupant(offered)) {
            draftMismatch(m.server, m.paneId, m.draft, t.pane)
            return
        }
        val rebound = m.draft.copy(target = t)
        setChatAnswerDraft(m.server, m.paneId, rebound)
        sendChatAnswerDraft(t, question, rebound, delivered)
    }

    private fun draftMismatch(server: String, paneId: String, draft: ChatAnswerDraft, now: Pane?) {
        val real = now?.takeIf { !it.isProbe && !it.agent.isNullOrBlank() }
        chatDraftMismatch = DraftMismatch(server, paneId, real?.agentName ?: "the agent", draft, real)
        flash(CHAT_DRAFT_OCCUPANT_CHANGED)
    }

    /** True when [enqueue] said nothing itself (its own refusals, such as an unconfirmed Hermes chat, are kept). */
    private inline fun enqueueOrSay(say: String, enqueue: () -> Boolean): Boolean {
        val before = flashCount
        val ok = enqueue()
        if (!ok && flashCount == before) flash(say)
        return ok
    }

    /** 2.2.15: Send never fails silently: waits (retries) while in flight; else delivers, as plain queued text when no write-in fits. */
    internal fun sendChatAnswerDraft(target: CardTarget?, prompt: Prompt?, draft: ChatAnswerDraft, delivered: () -> Unit) {
        val text = draft.text.trim()
        if (text.isEmpty()) return
        val dest = target ?: draft.target
        val server = dest?.server ?: current?.id ?: return
        val paneId = dest?.pane?.id ?: return
        if (chatAnswerDraft(server, paneId) != draft) return
        if (target == null || answerInFlight(paneId)) {
            flash("Sending as soon as the pane is ready.")
            retryChatAnswerDraft(server, paneId, draft, delivered)
            return
        }
        // Never into another agent or session than the one the draft was typed for (agy F1).
        if (draft.target != null && !sameChatAnswerDestination(draft.target, target)) {
            draftMismatch(server, paneId, draft, target.pane)
            return
        }
        fun consumeDraft() {
            if (chatAnswerDraft(target.server, paneId) == draft) setChatAnswerDraft(target.server, paneId, null)
            delivered()
        }
        fun plainText() {
            if (enqueueOrSay(CHAT_DRAFT_STILL_WAITING) { enqueue(paneId, text, behindQuestion = prompt != null, displayedPane = target.pane, displayedServer = target.server) }) {
                consumeDraft()
            }
        }
        if (prompt == null) {
            sendClearedAnswerDraft(target, text, ::consumeDraft, draft)
            return
        }
        if (prompt.terminalReview || prompt.clipped) { plainText(); return }
        if (cardAnswerStillFits(draft.prompt, prompt)) {
            answerTyped(target, prompt, draft.choice, text, delivered = ::consumeDraft)
            return
        }
        val other = prompt.choices.singleOrNull { prompt.isClaudeWriteInChoice(it) }
        if (draft.prompt.isClaudeWriteInChoice(draft.choice) && other != null) {
            answerTyped(target, prompt, other, text, delivered = ::consumeDraft)
        } else plainText()
    }

    private fun sendClearedAnswerDraft(target: CardTarget, text: String, delivered: () -> Unit, draft: ChatAnswerDraft? = null) {
        answerOnce(target.pane.id, serverId = target.server) { h ->
            if (sendClearedAnswerDraft(h, target, text)) delivered()
            else if (!target.isCurrent(h) || !liveOccupantIs(h, target)) {
                // Another agent or session (or server) is there now: nothing is queued or sent (agy F1).
                if (draft != null) draftMismatch(target.server, target.pane.id, draft, pane(target.pane.id))
                else flash(QUEUED_OCCUPANT_CHANGED)
            } else if (enqueueOrSay(CHAT_DRAFT_STILL_WAITING) { enqueue(target.pane.id, text, behindQuestion = true, displayedPane = target.pane, displayedServer = target.server) }) {
                delivered()
            }
            readAfter(target.server, target.pane.id)
        }
    }

    /** An explicit Chat Send can resume at the same terminal's now-empty composer. */
    internal fun sendToFreshClaudeComposer(target: CardTarget?, text: String, delivered: () -> Unit) {
        if (target?.pane?.agent == "claude" && text.isNotBlank()) sendClearedAnswerDraft(target, text, delivered)
    }

    /** The occupant read from the computer right now is the one the target names (never the app's cached pane list). */
    private suspend fun liveOccupantIs(h: Herdr, target: CardTarget): Boolean =
        h.cardPaneGuarded(target.pane.id, target.connection)?.first?.let { target.pane.sameCardOccupant(it) } == true

    private suspend fun sendClearedAnswerDraft(h: Herdr, target: CardTarget, text: String): Boolean {
        val id = target.pane.id
        val (live, occupant) = h.cardPaneGuarded(id, target.connection) ?: return false
        if (h.backend != Backend.TUI || occupant == null || live.scrollOffset != 0 ||
            !target.pane.sameCardOccupant(live) || !target.isCurrent(h) || hermesGatewayHolds(live)) return false
        val raw = h.readStyledViewport(id, target.connection)
        val plain = com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw)
        val empty = if (live.agent == "claude")
            com.billmongan.herdrdroid.herdr.claudeComposerRegion(plain)?.trim() == "❯"
        else com.billmongan.herdrdroid.herdr.inputLineOf(raw, live.agent) == ""
        if (!target.isCurrent(h) || !empty ||
            detectPrompt(raw, false, live.agent, versionOf(id)) != null ||
            com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(plain) != null ||
            com.billmongan.herdrdroid.herdr.composerDraftOf(raw, live.agent) != null) return false
        val guard = CardGuard(occupant,
            com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, live.agent))
        h.sendCardInput(id, CardInput.Submit(text), guard, target.connection,
            WritePermit { foreground && target.isCurrent(h) })
        return true
    }

    private fun answerCardInput(target: CardTarget?, shown: Prompt, label: String, delivered: () -> Unit = {},
        /** OpenCode's question dialog (2.1.2): allowed through [freshAnswer]'s guarded checks. */
        guarded: Boolean = false,
        /** 2.2.7: told the guard of the fresh read, for a [send] that goes through [Herdr.sendCardInput]. */
        onGuard: (CardGuard?) -> Unit = {},
        /** 2.2.8: told why nothing was sent. */
        feedback: ((String) -> Unit)? = null,
        /** 2.2.13: a refusal text that depends on what the send did (a partial native edit). */
        refusal: (() -> String?)? = null,
        /** 2.2.15: whether a fresh read is still the card's question, when a field's text may differ from the card's read. */
        fits: ((Prompt, Prompt) -> Boolean)? = null,
        /** 2.2.19: whether the sent input is an answer for the chat's history (Next only moves on). */
        noted: Boolean = true,
        send: suspend (Herdr, CardTarget, Prompt) -> Boolean,
    ) {
        val refused0 = "The current answer field could not be verified. Wait for the card to refresh and try again."
        if (target == null || shown.terminalReview || shown.hermesClarify && !shown.hermesTypedClarify ||
            (shown.openCodeQuestionFrame != null && !guarded)) { flash(refused0); feedback?.invoke(refused0); return }
        val id = target.pane.id
        val savedDraft = chatAnswerDraft(target.server, id)?.takeIf { sameChatAnswerDestination(it.target, target) }
        // 2.2.20: a held answer is for its question only: never sent as a message once that is gone, and it always says why.
        val retainedDraft = savedDraft.takeUnless { target.held }
        answerOnce(id, feedback, serverId = target.server) { h ->
            var gone = false
            var otherOccupant = false
            var unavailable = false
            val checked = target.freshAnswerRetried(h, shown, onGone = { gone = true },
                fits = { old, candidate -> (fits?.invoke(old, candidate) ?: cardAnswerStillFits(old, candidate)) ||
                    savedDraft != null && claudeChatAnswerFits(old, candidate) },
                onOccupant = { otherOccupant = true }, onUnavailable = { unavailable = true })
            val fresh = checked?.first
            onGuard(checked?.second)
            if (fresh == null && gone && shown.ompApproval && retainedDraft?.text?.trim() != label) {
                flash(OMP_ANSWERED_NOTE); feedback?.invoke(OMP_ANSWERED_NOTE); readAfter(target.server, id); return@answerOnce
            }
            // 2.2.8: the dialog on screen isn't the one the card shows: the card shows it now instead.
            if (fresh == null) {
                if (otherOccupant) {
                    // 2.2.18: never silent.
                    flash(OCCUPANT_REFUSAL); feedback?.invoke(OCCUPANT_REFUSAL)
                    readAfter(target.server, id)
                } else if (gone) {
                    if (retainedDraft?.text?.trim() == label && label.isNotBlank() &&
                        sendClearedAnswerDraft(h, target, label)) delivered()
                    else { flash(QUESTION_GONE_NOTE); feedback?.invoke(QUESTION_GONE_NOTE) }
                    readAfter(target.server, id)
                    if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|$id")
                } else if (unavailable && !shown.codexQueued && !shown.codexQuestion) {
                    // Keep a saved draft's own note. Codex refreshes its picker and keeps the draft below.
                    if (retainedDraft == null) {
                        flash(QUESTION_UNVERIFIED_NOTE)
                        feedback?.invoke(QUESTION_UNVERIFIED_NOTE)
                    }
                } else {
                    if (retainedDraft == null || shown.codexQueued || shown.codexQuestion) currentCardNote(feedback)
                    cardUpdated(target.server, id)
                    if (target.isCurrent(h)) readAfter(target.server, id)
                }
                return@answerOnce
            }
            if (!send(h, target, fresh)) {
                val refused = refusal?.invoke() ?: refused0
                flash(refused); feedback?.invoke(refused); return@answerOnce
            }
            tallAskScans.remove("${target.server}|$id")
            delivered()
            if (noted) noteAnswer(id, shown, label, serverId = target.server)
            refreshAnsweredModel(target, fresh)
            readAfter(target.server, id)
            if (target.questionsVisit >= 0) questionsFeed.reread("${target.server}|$id")
        }
    }

    /** 2.2.14: how long a card answer waits for the pane's lane (a held-send check, a tall-Ask scan) before it is refused. */
    @Volatile internal var answerLaneWaitMs = 8_000L

    /**
     * 2.2.15 (Bill: answer every question on every server from the Questions screen): the pane's own server,
     * the open one by default or [serverId] for a Questions entry on another connected server, with that server's
     * own client; every later check compares against that client, never the open server's.
     */
    private fun answerOnce(paneId: String, feedback: ((String) -> Unit)? = null,
        replacement: CarryRequest? = null, serverId: String? = null, run: suspend (Herdr) -> Unit) {
        fun say(m: String) { flash(m); feedback?.invoke(m) }
        if (current == null) return say("Not sent. No server is open.")
        val server = serverId ?: current?.id ?: run { return say("Not sent. No server is open.") }
        val client = clientFor(server)
        if (client == null || !serverLive(server)) { return say(ANSWER_NO_LINK) }
        fun same() = clientFor(server) === client && serverLive(server)
        val key = server to paneId
        // The same card's answer already on its way: a second tap is never a second send.
        if (!beginAnswer(key)) { return say(ANSWER_LANE_BUSY) }
        val immediate = paneDispatch.tryAcquire(key)
        val attempt = answerAttempt.get()
        val job = viewModelScope.launch(attempt?.let { answerAttempt.asContextElement(it) } ?: kotlin.coroutines.EmptyCoroutineContext) {
            // 2.2.14 (Bill: card taps refused with "Another input is already being sent" while a held-send
            // check or a tall-Ask scan held the pane's lane): wait for the lane, bounded, instead of refusing.
            val release = immediate ?: run {
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: the pane's lane is busy; waiting for it")
                kotlinx.coroutines.withTimeoutOrNull(answerLaneWaitMs) { paneDispatch.acquire(key) }
            }
            if (release == null) {
                answeringCards = answeringCards - key
                say(ANSWER_LANE_BUSY)
                return@launch
            }
            try {
                if (!same()) return@launch say(ANSWER_LINK_CHANGED)
                run(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.billmongan.herdrdroid.herdr.CardChanged) {
                // 2.2.7 (Bill, "check right before send"): nothing was typed. 2.2.8 (Bill: "I don't like
                // the 'question changed, won't send'"): the card shows what is on screen now, with its buttons.
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: the dialog's rows differed at the send; nothing typed, card updated")
                if (same()) {
                    cardUpdated(server, paneId, replacement)
                    // 2.2.18: never silent; a carried answer says so on the card itself.
                    if (carriedAnswer?.target?.let { it.server == server && it.pane.id == paneId } != true) say(CURRENT_CARD_NOTE)
                    if (same()) readAfter(server, paneId)
                }
            } catch (e: AskIsNew) {
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: an answer that waited has no proof of its question; nothing typed")
                say(ANSWER_ASK_IS_NEW)
                if (same()) readAfter(server, paneId)
            } catch (e: HermesSessionUnconfirmed) {
                // The chat and the pane disagree: sendCheckedCardInput already said so; not "could not confirm delivery".
                feedback?.invoke(hermesUnconfirmedNote)
            } catch (e: DeliveryUncertain) {
                // 2.2.8 (Codex's re-review 6): the check passed and the keys began, then failed: never resent.
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: the keys failed after the check passed; they may have gone in")
                flash(CARD_MAY_HAVE_SENT)
                feedback?.invoke(CARD_MAY_HAVE_SENT)
                if (same()) readAfter(server, paneId)
            } catch (e: com.billmongan.herdrdroid.herdr.OccupantChanged) {
                // 2.2.8: another agent or session is in the pane: nothing typed, and no retry.
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: another occupant is in the pane; not sent")
                say(OCCUPANT_REFUSAL)
                if (same()) readAfter(server, paneId)
            } catch (e: CardCheckFailed) {
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: the check before the keys failed; not sent")
                say(if (key in typedNoEnter) CARD_TYPED_NO_ENTER else if (e.busy) e.message.orEmpty() else "The pane could not be checked. Refreshing the question in Chat.")
                if (same()) readAfter(server, paneId)
            } catch (e: Exception) {
                if (e is LinkDown && herdr === client && server == current?.id) linkLost(e)
                say(if (e is HerdrError && e.exit == com.billmongan.herdrdroid.herdr.NO_CHANNEL) "Not sent. ${e.message}"
                    else "Could not confirm delivery. Refresh the question before trying again.")
                if (same()) readAfter(server, paneId)
            } finally {
                typedNoEnter.remove(key)
                answeringCards = answeringCards - key
                release()
            }
        }
        attempt?.job = job
    }

    /**
     * Bill (2026-11-25): a tapped approve-from-now-on option waiting on "Approve everything from now on?"
     * ([com.billmongan.herdrdroid.herdr.approveAllAsk]); nothing is sent until [confirmApproveAll].
     */
    internal data class ApproveAllPending(
        val paneId: String, val serverId: String?, val prompt: Prompt, val choice: Choice, val target: CardTarget?,
        val ask: com.billmongan.herdrdroid.herdr.ApproveAllAsk, val feedback: ((String) -> Unit)?,
        /** 2.2.20: the held answer this asks about; Confirm sends it, with or without a link. */
        val answer: HeldAnswer? = null,
    ) {
        val inQuestions: Boolean get() = answer?.fromQuestions ?: (target != null && target.questionsVisit >= 0)
    }
    internal var approveAllPending by mutableStateOf<ApproveAllPending?>(null)
        private set

    /** Asks first for an approve-from-now-on option of [a]; false when [choice] is not one. */
    internal fun askApproveAll(a: HeldAnswer, choice: Choice): Boolean {
        val ask = com.billmongan.herdrdroid.herdr.approveAllAsk(a.prompt, choice) ?: return false
        approveAllPending = ApproveAllPending(a.pane.id, a.server, a.prompt, choice, null, ask, a.feedback, a)
        return true
    }

    /** Cancel on the confirmation: nothing is sent. */
    fun cancelApproveAll() { approveAllPending = null }

    /**
     * Confirm on the confirmation: the option goes as any card answer does, under the same check of the
     * dialog right before its keys, so a label that changed since the card is no send: the card is
     * redrawn. A label the app can't show whole or reach is never sent from here.
     */
    fun confirmApproveAll() {
        val p = approveAllPending ?: return
        approveAllPending = null
        if (p.ask.reason != null) return
        if (p.answer != null) { giveAnswer(p.answer, confirmed = true); return }
        if (p.serverId != (p.target?.server ?: current?.id)) return
        answerChoice(p.paneId, p.prompt, p.choice, target = p.target, feedback = p.feedback, confirmed = true)
    }

    /** Wait for Claude's native dialog to acknowledge an explicit Chat tap. Never send another key here. */
    private suspend fun CardTarget.readClaudeStepAnswer(h: Herdr, before: Prompt, choice: Choice, priorViewport: String,
        verifiedWriteIn: String? = null): Boolean {
        val tabs = before.shownParts().tabs
        val current = tabs.indexOfFirst { it.current }
        if (current < 0) return false
        val submit = tabs[current].submit
        val singleAnswer = if (tabs.none { it.submit } && !before.multi) verifiedWriteIn ?: choice.label else null
        fun matchesReceipt(viewport: String) = if (singleAnswer != null)
            com.billmongan.herdrdroid.herdr.claudeWriteInReceipt(before, singleAnswer, viewport)
        else submit && com.billmongan.herdrdroid.herdr.claudeSubmitReceipt(before, viewport)
        // 2.2.14 (grok's review, finding 5): the same answer can already be on screen from before the keys.
        // Then only a receipt newer than the keys counts: one more "Answered Claude's questions" block.
        val priorReceipts = if (matchesReceipt(priorViewport))
            com.billmongan.herdrdroid.herdr.claudeAnswerReceiptCount(priorViewport) else -1
        fun newReceipt(viewport: String) = matchesReceipt(viewport) &&
            (priorReceipts < 0 || com.billmongan.herdrdroid.herdr.claudeAnswerReceiptCount(viewport) > priorReceipts)
        val checkbox = choice != before.claudeCheckboxAction && com.billmongan.herdrdroid.herdr.isCheckbox(choice.label)
        val id = pane.id
        repeat(5) { attempt ->
            if (attempt > 0) delay(300)
            if (!isCurrent(h) || !foreground) return false
            val raw = h.readStyledViewport(id, connection, timeoutSeconds = 3)
            val live = h.cardPane(id, connection) ?: return false
            if (!live.sameCardOccupant(pane) || live.scrollOffset != 0 || !isCurrent(h) || !foreground) return false
            val styled = com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(raw)
            val after = detectPrompt(styled, live.status == Status.NEEDS_YOU, live.agent, versionOf(id))
            if (submit || singleAnswer != null) {
                if (after == null && newReceipt(styled)) {
                    if (live.status == Status.NEEDS_YOU) {
                        val status = if (com.billmongan.herdrdroid.herdr.composerFooterSaysWorking(raw, live.agent)) Status.WORKING else Status.IDLE
                        val frame = TerminalFrame(if (held) cardTarget(id) ?: this else this, live, styled, null, System.currentTimeMillis())
                        val watch = TerminalAnswerWatch(frame, null, null, null).also {
                            it.status = status
                            it.alertResolved = true
                        }
                        terminalAnswerWatch = watch
                        terminalDismissals[server to id] = TerminalDismissal(watch, status)
                    }
                    return true
                }
            } else if (after?.let { it.claudeAsk && !it.terminalReview } == true ||
                verifiedWriteIn != null && before.recoveredClaudeAsk) {
                val bar = com.billmongan.herdrdroid.herdr.QuestionPills.bar(styled)
                if (bar != null && bar.marked && bar.titles == tabs.map { it.title }) {
                    if (checkbox && bar.current == current) {
                        val row = after?.choices?.singleOrNull { it.keys == choice.keys }
                        if (row != null && com.billmongan.herdrdroid.herdr.isCheckbox(row.label) &&
                            row.label.substringAfter("] ") == choice.label.substringAfter("] ") &&
                            row.label.startsWith("[ ]") != choice.label.startsWith("[ ]")) return true
                    } else if (!checkbox && bar.current == current + 1 && bar.tabs[current].done &&
                        (choice == before.claudeCheckboxAction || !tabs[current].done || verifiedWriteIn != null ||
                            !com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(choice.label))) return true
                }
            }
        }
        return false
    }

    /**
     * 2.2.15 (Bill, 2026-12-04: "I can click approve but it just comes back up again with the same question
     * ... I have to go to terminal View and hit enter there"): the receipt of a card's answer. After the
     * keys, the screen is read again ([com.billmongan.herdrdroid.herdr.submitReceipt]). Gone: answered,
     * nothing more. The very same dialog with the chosen option highlighted and nothing else changed, read
     * twice the same: its Enter was lost, so Enter goes once more, under the occupant and exact-screen check
     * of that read ([sendCheckedCardInput]); never twice, never another option. Anything else, or anything
     * uncertain, sends nothing more. Returns what to tell the user when the dialog is still waiting.
     */
    /** 2.2.15: the receipt's waits, on a background clock (the main thread's clock stands still in tests). */
    @Volatile internal var submitReceiptPause: suspend (Long) -> Unit = { ms -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { delay(ms) } }

    private suspend fun CardTarget.submitReceiptAfter(h: Herdr, shown: Prompt, choice: com.billmongan.herdrdroid.herdr.Choice,
        sentKeys: List<String>, before: String, agentName: String): String? {
        if (before.isEmpty() || !isCurrent(h)) return null
        val waiting = "$agentName still shows this question: the answer did not go through. Nothing more was sent; answer it again here or in Terminal."
        suspend fun read(): Triple<Prompt, CardGuard?, String>? {
            var raw = ""
            val got = freshAnswerGuarded(h, shown, onViewport = { raw = it }, fits = { _, _ -> true }) ?: return null
            return Triple(got.first, got.second, raw)
        }
        // A look at once (most answers are already gone), then one more after a redraw's time.
        val glance = read() ?: return null
        if (com.billmongan.herdrdroid.herdr.submitReceipt(before, glance.third, shown, glance.first, choice, sentKeys) ==
            com.billmongan.herdrdroid.herdr.SubmitReceipt.GONE) return null
        submitReceiptPause(SUBMIT_RECEIPT_MS)
        val first = read() ?: return null
        when (com.billmongan.herdrdroid.herdr.submitReceipt(before, first.third, shown, first.first, choice, sentKeys)) {
            com.billmongan.herdrdroid.herdr.SubmitReceipt.GONE -> return null
            com.billmongan.herdrdroid.herdr.SubmitReceipt.WAITING -> {
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: the answered dialog is still showing; nothing more sent")
                return waiting
            }
            com.billmongan.herdrdroid.herdr.SubmitReceipt.LOST_ENTER -> {}
        }
        // The same state on a second read, so nothing is still drawing: only then the one extra Enter.
        submitReceiptPause(SUBMIT_STABLE_MS)
        val second = read() ?: return null
        val guard = second.second
        if (guard == null || second.third != first.third ||
            com.billmongan.herdrdroid.herdr.submitReceipt(before, second.third, shown, second.first, choice, sentKeys) != com.billmongan.herdrdroid.herdr.SubmitReceipt.LOST_ENTER) {
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: the answered dialog is still showing but not settled; nothing more sent")
            return waiting
        }
        com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: Enter did not land on \"${choice.label.take(40)}\" (still highlighted, nothing else changed); pressing Enter once more")
        try {
            sendCheckedCardInput(h, server, pane.id, second.first, CardInput.Keys(listOf("enter")), guard, connection, remembered = false)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: the extra Enter was not sent (${e.javaClass.simpleName})")
            return waiting
        }
        submitReceiptPause(SUBMIT_RECEIPT_MS)
        val third = read() ?: return null
        return if (com.billmongan.herdrdroid.herdr.cardAnswerStillFits(shown, third.first)) {
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${pane.id}: still showing after the extra Enter; nothing more sent")
            waiting
        } else null
    }

    /** One blocked episode of a Vibe pane (until herdr stops calling it blocked): whether Left was pressed, and what it showed. */
    private class VibeEpisode {
        @Volatile var tried = false
        @Volatile var leftSent = false
        @Volatile var running = false
        @Volatile var busy = false
        @Volatile var escTries = 0
    }
    private val vibeEpisodes = java.util.concurrent.ConcurrentHashMap<String, VibeEpisode>()
    private fun vibeEpisode(serverId: String?, p: Pane, end: Boolean = false): VibeEpisode {
        val key = "$serverId|${p.id}|${p.terminalId}|${p.sessionId}"
        if (end) { vibeEpisodes.remove(key); return VibeEpisode() }
        return vibeEpisodes.getOrPut(key) { VibeEpisode() }
    }

    /** Whether a reveal could still act on this episode: not tried yet, or Left was sent and its browser may still be open. */
    private fun vibeRevealOpen(ep: VibeEpisode) = !ep.running && !ep.busy && (!ep.tried || ep.leftSent && ep.escTries < 3)

    /**
     * 2.2.15 (Bill: a Vibe question card he could not see): a blocked Vibe pane whose main view shows only "Waiting for N
     * subagent" has its prompt behind the subagent view. Left (navigation only, never an answer, never Enter) is pressed
     * once per blocked episode, only after every guard passed and under a fresh read that shows exactly that wait. The
     * result is read for up to 2 s. A "Permission for ..." box is a normal approval card. The session browser Left may
     * open is closed with Esc, under a digest of that very screen, and only when the browser is seen closed again is the
     * pane working on a subagent; a session marked waiting stays a card to open. One reveal runs per episode at a time.
     * True when it acted.
     */
    internal suspend fun vibeRevealHidden(h: Herdr, serverId: String, pane: Pane, connection: Any): Boolean {
        val ep = vibeEpisode(serverId, pane)
        synchronized(ep) {
            if (!vibeRevealOpen(ep)) return false
            ep.busy = true
        }
        try {
            val (live, occupant) = h.cardPaneGuarded(pane.id, connection) ?: return false
            if (occupant == null || h.backend != Backend.TUI || live.scrollOffset != 0 || !pane.sameCardOccupant(live) ||
                live.status != Status.NEEDS_YOU || !foreground || locked) return false
            suspend fun read(): Pair<String, String> {
                val raw = h.readStyledViewport(pane.id, connection)
                return raw to com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw))
            }
            suspend fun closeBrowser(raw: String, plain: String): Boolean {
                if (com.billmongan.herdrdroid.herdr.vibeBrowserWaitingSession(plain)) return false
                val (live2, occupant2) = h.cardPaneGuarded(pane.id, connection) ?: return false
                if (occupant2 == null || !pane.sameCardOccupant(live2)) return false
                ep.escTries++
                try {
                    sendCheckedCardInput(h, serverId, pane.id, Prompt("", emptyList()), CardInput.Keys(listOf("esc")),
                        CardGuard(occupant2, com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, "vibe")), connection, remembered = false)
                } catch (_: com.billmongan.herdrdroid.herdr.CardChanged) { return false
                } catch (_: CardCheckFailed) { return false }
                delay(300)
                if (!com.billmongan.herdrdroid.herdr.vibeSessionBrowser(read().second)) ep.running = true
                return true
            }
            val (raw, plain) = read()
            if (ep.leftSent) {
                // A browser that opened after the first look is closed the same way, never left behind.
                return com.billmongan.herdrdroid.herdr.vibeSessionBrowser(plain) && closeBrowser(raw, plain)
            }
            val wait = com.billmongan.herdrdroid.herdr.vibeSubagentWait(plain, true) ?: return false
            ep.tried = true
            // The wait line's timer ticks, so the guard checks the occupant; the fresh read above is what proved the screen.
            try {
                sendCheckedCardInput(h, serverId, pane.id, wait, CardInput.Keys(listOf("left")),
                    CardGuard(occupant, "-"), connection, remembered = false)
            } catch (_: com.billmongan.herdrdroid.herdr.CardChanged) { ep.tried = false; return false
            } catch (_: CardCheckFailed) { ep.tried = false; return false }
            ep.leftSent = true
            repeat(6) {
                delay(300)
                val (r2, p2) = read()
                if (com.billmongan.herdrdroid.herdr.vibeSessionBrowser(p2)) { closeBrowser(r2, p2); return true }
                if (com.billmongan.herdrdroid.herdr.vibeSubagentWait(p2, true) == null) return true
            }
            return true
        } finally {
            ep.busy = false
        }
    }

    /** The open pane's reveal, once per episode, from [readPane]. */
    internal fun autoRevealVibe(serverId: String, paneId: String, p: Prompt?, owner: CardTarget?, screenText: String) {
        if (owner == null || owner.pane.agent?.equals("vibe", true) != true) return
        // The first Left needs the wait card; a browser it opened late is closed whatever the card now shows.
        val ep0 = vibeEpisode(serverId, owner.pane)
        val lateBrowser = ep0.leftSent && !ep0.running &&
            com.billmongan.herdrdroid.herdr.vibeSessionBrowser(com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(screenText)))
        if (!lateBrowser && !com.billmongan.herdrdroid.herdr.isVibeSubagentWaitCard(p)) return
        if (!foreground || locked || probePane(serverId, paneId) || owner.server != serverId || answerInFlight(serverId, paneId)) return
        if (!vibeRevealOpen(vibeEpisode(serverId, owner.pane))) return
        answerOnce(paneId, serverId = owner.server) { h ->
            vibeRevealHidden(h, owner.server, owner.pane, owner.connection)
            readAfter(owner.server, paneId)
        }
    }

    private val autoShownFull = object : LinkedHashMap<String, Int>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 32
    }

    /** 2.2.15: a cut Hermes command gets Show full command pressed (3 tries); it only expands, never approves. */
    internal fun autoShowFullCommand(serverId: String, paneId: String, p: Prompt?, owner: CardTarget?) {
        if (p == null || owner == null || p.terminalReview || p.approvalIdentity == null) return
        if (!foreground || locked || probePane(serverId, paneId) || owner.pane.agent != "hermes" ||
            owner.server != serverId || hermesUnconfirmed(paneId)) return
        if (p.choices.any { it.label == "Allow once" }) return
        val show = p.choices.singleOrNull { it.label == "Show full command" } ?: return
        val key = "$serverId|$paneId|${p.approvalIdentity.hashCode()}"
        val tries = autoShownFull[key] ?: 0
        if (tries >= 3 || answerInFlight(serverId, paneId)) return
        autoShownFull[key] = tries + 1
        answerChoice(paneId, p, show, target = owner, expandOnly = true)
    }

    internal fun answerChoice(paneId: String, prompt: Prompt, choice: Choice,
        voiceAllowed: (() -> Boolean)? = null,
        target: CardTarget? = cardTarget(paneId), confirmed: Boolean = false,
        feedback: ((String) -> Unit)? = null,
        onDelivered: (() -> Unit)? = null,
        /** 2.2.15 (agy F4): Show full command only expands: no answered-card hold, no history entry. */
        expandOnly: Boolean = false,
    ) {
        // The answer goes into the history only once it was sent (1.3.2, from a code review).
        if (prompt.terminalReview) return
        if (target != null && target.pane.id != paneId) {
            flash("Not sent. The question belongs to another pane."); feedback?.invoke("Not sent. The question belongs to another pane."); return
        }
        if (choice.keys == com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT) {
            if (voiceAllowed != null) { feedback?.invoke("Open Chat to submit the answers."); return }
            var guard: CardGuard? = null
            answerCardInput(target, prompt, choice.label, onGuard = { guard = it }, feedback = feedback) { h, t, fresh -> submitOmpAsk(h, t, prompt, fresh, guard) }
            return
        }
        if (prompt.ompAsk != null && choice.keys == "esc" && choice.label == com.billmongan.herdrdroid.herdr.OmpAsk.CANCEL_LABEL && voiceAllowed == null) {
            cancelOmpAsk(target, prompt, choice, feedback)
            return
        }
        if (choice.keys.startsWith("grok-privacy:") && voiceAllowed == null) {
            answerCardInput(target, prompt, choice.label, feedback = feedback) { h, t, fresh ->
                if (choice !in fresh.choices) return@answerCardInput false
                answerGrokPrivacy(h, paneId, optIn = choice.keys == com.billmongan.herdrdroid.herdr.GROK_PRIVACY_IN,
                    connection = t.connection)?.let { throw IllegalStateException(it) }
                viewModelScope.launch { refreshPanes() }
                true
            }
            return
        }
        fun report(message: String) { flash(message); feedback?.invoke(message) }
        // Bill (2026-11-25): an approve-from-now-on option asks "Approve everything from now on?" first;
        // voice never answers one. One the app can't show whole or reach is never sent.
        val ask = com.billmongan.herdrdroid.herdr.approveAllAsk(prompt, choice)
        if (ask != null && (!confirmed || voiceAllowed != null)) {
            if (voiceAllowed != null) { report(ask.reason ?: "Not sent by voice: it approves from now on. Use the card."); return }
            approveAllPending = ApproveAllPending(paneId, target?.server ?: current?.id, prompt, choice, target, ask, feedback)
            return
        }
        com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason(prompt, choice)?.let { report(it); return }
        if (prompt.clipped) { report(CLIPPED_NOTE); return }
        // 2.2.18: a tap that reaches here while the app is locked says so, not that the question changed.
        if (locked) { report(LOCKED_ANSWER_NOTE); return }
        if (prompt.compactAsk != null) {
            if (voiceAllowed == null) answerCompactAsk(target, prompt, choice, null, feedback) { onDelivered?.invoke() }
            else feedback?.invoke("Open Chat to answer this question.")
            return
        }
        if (prompt.codexQueued) {
            if (voiceAllowed == null) answerCodexQueued(target, prompt, choice, null, feedback) { onDelivered?.invoke() }
            else feedback?.invoke("Open Chat to answer this question.")
            return
        }
        val agentName = paneOn(target?.server, paneId)?.agentName ?: "the agent"
        com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: tapped \"${choice.label.take(60)}\" (option ${choice.keys}, highlighted ${prompt.selected})")
        val nativeChat = voiceAllowed == null && target?.questionsVisit == -1L &&
            prompt.hasNativeClaudeChatAnswer()
        // A held answer's carry belongs to the screen showing its card, when one does (2.2.20).
        val onScreen = if (target?.held != true) target else (cardTarget(paneId) ?: questionsCardTarget(paneId, target.server))
            ?.takeIf { it.server == target.server && it.pane.sameCardOccupant(target.pane) }
        val replacement = onScreen?.takeUnless { nativeChat }?.let { CarryRequest(it, prompt, choice.label) }
        answerOnce(paneId, feedback, replacement, serverId = target?.server) { h ->
            suspend fun reread(message: String) {
                readAfter(target?.server, paneId)
                report(message)
            }
            // Match the displayed card, but calculate its keys from the current highlight.
            var gone = false
            var otherOccupant = false
            var unavailable = false
            var priorViewport = ""
            // 2.2.18: a first read that doesn't fit is read once more before the tap is refused.
            // A tap on an old card must not answer a new question with the same words: when the final read
            // still doesn't fit the tapped card, the tapped answer is carried instead, never sent.
            val fitsRule: (Prompt, Prompt) -> Boolean =
                { shown, candidate -> if (nativeChat) claudeChatAnswerFits(shown, candidate) else cardAnswerStillFits(shown, candidate) }
            val checked = target?.freshAnswerRetried(h, prompt, onGone = { gone = true }, onViewport = { priorViewport = it },
                fits = fitsRule,
                onOccupant = { otherOccupant = true }, onUnavailable = { unavailable = true })
            val fresh = checked?.first
            val guard = checked?.second
            val liveChoice = if (nativeChat && choice in prompt.answerRows())
                fresh?.answerRows()?.singleOrNull { it.keys == choice.keys } else choice
            if (target == null) {
                report("The current answer field could not be verified. Wait for the card to refresh and try again.")
                readAfter(target?.server, paneId)
                return@answerOnce
            }
            // 2.2.13: the ordinary Approve and Deny buttons get the same already-answered refusal as answerCardInput.
            if (fresh == null && gone && prompt.ompApproval) {
                report(OMP_ANSWERED_NOTE); readAfter(target?.server, paneId); return@answerOnce
            }
            if (fresh == null || !fitsRule(prompt, fresh) || liveChoice == null || liveChoice !in fresh.answerRows() ||
                fresh.clipped || com.billmongan.herdrdroid.herdr.blockedChoiceReason(liveChoice) != null) {
                // 2.2.8: the dialog on screen isn't the one the card shows: the card shows it now instead.
                // 2.2.13: with the tapped answer carried over, one tap on it sends it to this question.
                // 2.2.18 (Bill: "I can't always respond to question cards"): never silent. A pane with another
                // occupant, an unavailable or missing question, and a changed question each give the reason.
                // A carried answer explains the change on the card. Voice still needs a spoken result.
                if (otherOccupant) {
                    report(OCCUPANT_REFUSAL)
                    readAfter(target.server, paneId)
                } else if (gone) {
                    report(QUESTION_GONE_NOTE)
                    readAfter(target.server, paneId)
                } else if (unavailable) {
                    report(QUESTION_UNVERIFIED_NOTE)
                } else {
                    cardUpdated(target.server, paneId, replacement)
                    if (carriedAnswer?.target?.let { it.server == target.server && it.pane.id == paneId } != true) report(CURRENT_CARD_NOTE)
                    else if (voiceAllowed != null) feedback?.invoke(CURRENT_CARD_NOTE)
                    if (target.isCurrent(h)) readAfter(target.server, paneId)
                }
                return@answerOnce
            }
            val choice = liveChoice
            // 2.2.15: an update's approval starts a followed update: only from the card, and one at a time per pane.
            val updateOffer = com.billmongan.herdrdroid.herdr.AgentUpdates.offer(target.pane.agent, fresh)
                ?.takeIf { com.billmongan.herdrdroid.herdr.AgentUpdates.isApproval(target.pane.agent, fresh, choice) }
            if (updateOffer != null && voiceAllowed != null) { report(UPDATE_VOICE_NOTE); return@answerOnce }
            if (updateOffer != null && updateFollowing(target.server, paneId)) { report(UPDATE_RUNNING_NOTE); return@answerOnce }
            val keys = if (voiceAllowed == null) com.billmongan.herdrdroid.herdr.menuKeys(fresh, choice)
                else com.billmongan.herdrdroid.voice.voiceCardKeys(fresh, choice)
            if ((fresh.claudeAsk || fresh.claudeCheckboxAction != null) && keys == null) {
                reread("The selected row was not visible. Try the current card.")
                return@answerOnce
            }
            if (fresh.guardedShortcutApproval && (guard == null || keys == null || voiceAllowed != null ||
                    fresh.agyApproval && keys != listOf("ctrl+k"))) {
                reread("The live approval could not be verified. Try the current card.")
                return@answerOnce
            }
            if (fresh.hermesClarify && (keys == null || guard == null || voiceAllowed != null)) {
                report("Not sent. Open Chat to choose an answer.")
                return@answerOnce
            }
            if (target.pane.agent == "claude" && choice.label.equals("Submit answers", true) && keys?.lastOrNull() != "enter") {
                reread("The Submit row was not visible. Try the current card.")
                return@answerOnce
            }
            // Muse's quota warning (2.1.0): only arrows from a highlight seen in the live styled read,
            // never a typed digit.
            if (fresh.museQuota && keys == null) {
                reread("The highlighted option was not visible. Try the current card.")
                return@answerOnce
            }
            if (fresh.openCodePermission && (keys == null || guard == null)) {
                reread("The selected permission button was not visible. Try the current card.")
                return@answerOnce
            }
            // 2.2.15 (Codex's review 2): Copilot's and Grok's ask dialogs take keys only under a screen check; the
            // Hermes Telegram pane's command and Enter only as one checked request, and only in that pane (final review:
            // codex finding 7, agy finding 6).
            if ((fresh.copilotAsk || fresh.grokAsk || fresh.hermesTelegram) && guard == null ||
                com.billmongan.herdrdroid.herdr.HermesTelegramPrompt.forPane(fresh, target.pane) == null) {
                reread(FREE_TEXT_NO_CHECK)
                return@answerOnce
            }
            if (fresh.openCodeForm && (keys == null || guard == null || voiceAllowed != null)) {
                reread("The highlighted choice was not visible. Try the current card.")
                return@answerOnce
            }
            // 2.2.12: Oh My Pi's Ask and tool approval take only arrows and Enter: typed text in the
            // approval box denies the tool, and the Ask's Other row is answered by typing.
            if (keys == null && (fresh.ompAsk != null || fresh.ompForm != null || !com.billmongan.herdrdroid.herdr.cardMayTypeChoice(fresh, choice))) {
                report(if (fresh.ompAsk != null || fresh.ompForm != null || fresh.copilotAsk || fresh.grokAsk) "Not sent. Type your answer for this choice." else "The highlighted choice was not visible. Try the current card.")
                return@answerOnce
            }
            if (voiceAllowed != null && (!voiceAllowed() || keys == null)) {
                // 2.2.13 (Bill: "it shouldn't be rejecting my commands"; 2.2.8: never "question changed, won't send"):
                // the voice answer no longer fits this screen, so nothing goes; the card shows the question as it is now.
                feedback?.invoke("Use the current card to answer this question.")
                cardUpdated(target.server, paneId, replacement)
                return@answerOnce
            }

            val batchTabs = fresh.shownParts().tabs
            val nativeBatch = batchTabs.count { !it.submit } >= 2 && batchTabs.any { it.submit } &&
                fresh.dialogRows?.rows?.any { com.billmongan.herdrdroid.herdr.TAB_CURRENT_MARK in it } == true
            val nativeSingle = batchTabs.size == 1 && !fresh.multi && fresh.dialogRows != null
            val readClaudeStep = nativeChat && (nativeBatch || nativeSingle) &&
                (choice == fresh.claudeCheckboxAction || choice.label.equals("Submit answers", true) ||
                    batchTabs.none { it.current && it.submit } &&
                    !com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(choice.label))
            if (choice.label.trim().equals("Submit answers", true) &&
                (batchTabs.any { !it.submit && !it.done } ||
                    com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(fresh) ||
                    com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(prompt))) {
                report("Answer each question before submitting.")
                return@answerOnce
            }

            val age = if (expandOnly) null else recentAnswerAge(target.server, paneId) {
                if (nativeChat) claudeChatAnswerFits(it, fresh) else cardAnswerStillFits(it, fresh)
            }
            if (age != null) {
                com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: this card was answered ${age / 1000} s ago; not sent twice")
                withContext(Dispatchers.Main) { report("Already answered. Waiting for $agentName.") }
                readAfter(target?.server, paneId)
                return@answerOnce
            }

            // A transport error can leave delivery uncertain. Suppress another send to this same
            // card even when no receipt came back; a distinct live card can still be answered.
            val connection = target.connection
            var dispatchedKeys = keys
            if (voiceAllowed != null) {
                val key = target.server to paneId
                val permit = writeGate.open(key)
                if (permit == null) { report("Not sent. This pane is closing."); return@answerOnce }
                try {
                    if (!voiceAllowed()) { report("No answer was sent."); return@answerOnce }
                    rememberCardAnswer(target.server, paneId, fresh)
                    sendCheckedCardInput(h, target.server, paneId, fresh,
                        CardInput.Keys(checkNotNull(keys)), guard, connection, permit)
                } catch (_: com.billmongan.herdrdroid.herdr.WriteRevoked) {
                    report("Not sent. Voice control stopped or the pane closed.")
                    return@answerOnce
                } finally {
                    writeGate.finish(key, permit)
                }
            } else {
                if (!expandOnly) rememberCardAnswer(target.server, paneId, fresh)
                try {
                    sendCheckedCardInput(h, target.server, paneId, fresh,
                        if (keys != null) CardInput.Keys(keys)
                        else if (fresh.hermesTelegram && choice.pressEnter) CardInput.Submit(choice.keys)
                        else CardInput.Text(choice.keys, choice.pressEnter), guard, connection)
                } catch (e: com.billmongan.herdrdroid.herdr.CardChanged) {
                    // The atomic guard refused before any keys. Only a second complete read of
                    // the same question can authorize one fresh key sequence.
                    // hd2219 (Bill: "it should just verify the question and send automatically"): for every
                    // keyed answer, not only Claude's chat answer: the screen redrew between the app's read and
                    // the computer's check (a resize, a status row), and the same question still shows.
                    if (!nativeChat && keys == null) throw e
                    val (redrawn, newGuard) = target.freshAnswerRetried(h, prompt, onViewport = { priorViewport = it },
                        fits = { shown, candidate -> if (nativeChat) claudeChatAnswerFits(shown, candidate) else cardAnswerStillFits(shown, candidate) })
                        ?: throw e
                    com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: the screen redrew before the check; the same question is still there, sending to it")
                    val row = (if (nativeChat) redrawn.answerRows().singleOrNull { it.keys == choice.keys }
                        else choice.takeIf { it in redrawn.answerRows() }) ?: throw e
                    val redrawnKeys = com.billmongan.herdrdroid.herdr.menuKeys(redrawn, row) ?: throw e
                    if (newGuard == null) throw e
                    // The redrawn card passes the same refusals as the first read, and is answered by the same final key.
                    if (redrawn.clipped || com.billmongan.herdrdroid.herdr.blockedChoiceReason(row) != null ||
                        !nativeChat && redrawnKeys.lastOrNull() != keys?.lastOrNull() ||
                        fresh.guardedShortcutApproval && redrawnKeys != keys) throw e
                    rememberCardAnswer(target.server, paneId, redrawn)
                    sendCheckedCardInput(h, target.server, paneId, redrawn,
                        CardInput.Keys(redrawnKeys), newGuard, connection)
                    dispatchedKeys = redrawnKeys
                }
            }
            if (readClaudeStep && !target.readClaudeStepAnswer(h, fresh, choice, priorViewport)) {
                report("Keys sent. Claude's answer was not confirmed. Check the current question before trying again.")
                readAfter(target?.server, paneId)
                return@answerOnce
            }
            val sent = dispatchedKeys?.joinToString(" ") { keyName(it) } ?: choice.keys
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: sent $sent")
            if (voiceAllowed != null && target.isCurrent(h)) {
                // The live card may never have appeared in a chat poll. Record it only after delivery.
                observeQuestion(target.server, paneId, fresh, target.pane.status, agentName)
            }
            // Next and Submit here only advance the dialog, not answer or confirm it.
            if (!expandOnly && choice != fresh.claudeCheckboxAction) noteAnswer(paneId, prompt, choice.label, serverId = target.server)
            // Say what went (1.4.3): a tap that answers shows it at once.
            // A sent answer is a note on the screen, not a reason on the Questions view's entry.
            clearCarry(target.server, paneId)
            if (voiceAllowed != null) report("Sent $sent to $agentName: ${choice.label.take(40)}") else flash("Sent $sent to $agentName: ${choice.label.take(40)}")
            if (updateOffer != null) beginUpdateFollow(target, updateOffer)
            refreshAnsweredModel(target, fresh)
            if (onDelivered != null && target.isCurrent(h)) onDelivered()
            // 2.2.15 (Bill: "I can click approve but it just comes back up again"): read the screen after
            // the keys; a lost Enter on the very same dialog is pressed once more, under the same checks.
            if (voiceAllowed == null && !readClaudeStep && dispatchedKeys != null) {
                target.submitReceiptAfter(h, fresh, choice, dispatchedKeys, priorViewport, agentName)?.let { report(it) }
            }
            readAfter(target?.server, paneId)
            viewModelScope.launch { refreshPanes() }
        }
    }

    /** 2.2.8: [flash] for the screens (a short note that goes by itself). */
    fun flashNote(text: String) = flash(text)

    /**
     * 2.2.8 (Bill: "never show 'question changed, won't send'"): the pane's card as it is on screen now,
     * [cardUpdatedAt] marking it for a moment; a dialog that is gone takes its card with it. Nothing is sent.
     */
    var cardUpdatedAt by mutableStateOf<Pair<String, String>?>(null)
        private set

    private data class CarryRequest(val target: CardTarget, val shown: Prompt, val label: String)
    private data class CarriedAnswer(val target: CardTarget, val prompt: Prompt, val label: String)
    private var carriedAnswer by mutableStateOf<CarriedAnswer?>(null)

    private fun clearCarry(server: String, paneId: String) {
        val target = carriedAnswer?.target ?: return
        if (target.server == server && target.pane.id == paneId) carriedAnswer = null
    }

    internal fun invalidateCarry(server: String?, paneId: String, prompt: Prompt?, fromQuestions: Boolean) {
        val carry = carriedAnswer ?: return
        val target = carry.target
        if (target.server == server && target.pane.id == paneId && (target.questionsVisit >= 0) == fromQuestions &&
            (!target.isCurrent(target.client) || !cardAnswerStillFits(carry.prompt, prompt))) carriedAnswer = null
    }

    private fun invalidateQuestionsCarry(
        previous: List<com.billmongan.herdrdroid.questions.QuestionEntry>,
        next: List<com.billmongan.herdrdroid.questions.QuestionEntry>,
    ) {
        val target = carriedAnswer?.target?.takeIf { it.questionsVisit >= 0 } ?: return
        val old = previous.firstOrNull { it.source.serverId == target.server && it.source.pane.id == target.pane.id }
        val entry = next.firstOrNull { it.source.serverId == target.server && it.source.pane.id == target.pane.id }
        if (old == null && entry == null) return
        // A note alone is not a fresh observation of the previously displayed card.
        if (old != null && entry != null && old.prompt == entry.prompt && old.state == entry.state &&
            old.readAt == entry.readAt && old.source.connection === entry.source.connection &&
            old.source.pane.sameCardOccupant(entry.source.pane)) return
        val prompt = entry?.takeIf { it.state == com.billmongan.herdrdroid.questions.EntryState.READY &&
            it.source.pane.sameCardOccupant(target.pane) }?.prompt
        invalidateCarry(target.server, target.pane.id, prompt, fromQuestions = true)
    }

    private fun invalidateUnboundCarry() {
        val target = carriedAnswer?.target ?: return
        if (!target.isCurrent(target.client)) carriedAnswer = null
    }

    /** Whether the card now on screen for the pane points to the answer that did not go (2.2.8). */
    internal fun carriesAnswer(server: String, paneId: String): Boolean =
        carriedAnswer?.target?.let { it.server == server && it.pane.id == paneId && it.isCurrent(it.client) } == true

    internal fun carriedAnswerFor(paneId: String, prompt: Prompt): String? = carriedAnswer?.takeIf {
        it.target.pane.id == paneId && it.target.isCurrent(it.target.client) && cardAnswerStillFits(it.prompt, prompt)
    }?.label

    internal fun carriedAnswerFor(entry: com.billmongan.herdrdroid.questions.QuestionEntry): String? {
        val carry = carriedAnswer ?: return null
        val target = questionTargetFor(entry.source) ?: return null
        val prompt = entry.prompt ?: return null
        if (carry.target.questionsVisit < 0 || !target.pane.sameCardOccupant(carry.target.pane)) return null
        return carriedAnswerFor(target.pane.id, prompt)
    }

    private suspend fun cardUpdated(server: String, paneId: String, replacement: CarryRequest? = null) {
        val mark = server to paneId
        clearCarry(server, paneId)
        if (replacement != null) {
            val (target, shown, label) = replacement
            val h = target.client
            // This is only a hint. Verify a distinct, answerable replacement on the original visit;
            // an unreadable screen, changed occupant, or unchanged dialog never earns a carry.
            val checked = try {
                target.freshAnswerGuarded(h, shown, fits = { old, fresh ->
                    !cardAnswerStillFits(old, fresh) && !fresh.clipped && !fresh.claudeExitControl &&
                        fresh.choices.count { it.label == label } == 1
                })?.takeIf { (_, guard) ->
                    guard != null && h.cardPaneGuarded(paneId, target.connection)?.let { (pane, occupant) ->
                        occupant == guard.occupant && target.pane.sameCardOccupant(pane)
                    } == true && target.isCurrent(h)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (checked != null) {
                val carry = CarriedAnswer(target, checked.first, label)
                carriedAnswer = carry
                viewModelScope.launch { delay(60_000); if (carriedAnswer === carry) carriedAnswer = null }
            }
        }
        cardUpdatedAt = mark
        viewModelScope.launch { delay(4_000); if (cardUpdatedAt == mark) cardUpdatedAt = null }
        readAfter(server, paneId)
    }

    /** A short note on the screen that goes by itself after 5 seconds (1.4.3). */
    @Volatile private var flashCount = 0

    private fun currentCardNote(feedback: ((String) -> Unit)?) {
        if (feedback != null) feedback.invoke(CURRENT_CARD_NOTE) else flash(CURRENT_CARD_NOTE)
    }

    internal fun flash(text: String) {
        // 2.2.20: what a held answer's try has to say goes on its card, not in a notice ([HeldAnswer]).
        answerAttempt.get()?.let { it.said = text; return }
        flashCount++
        // 2.2.19: a refused or unconfirmed send never ends there: Chat offers the terminal's keys ([ChatRawAnswer]).
        armRawAnswerIfRefusal(text)
        notice = text
        viewModelScope.launch { delay(5_000); if (notice == text) notice = null }
    }

    /** A key as the card names it: "↓", "Enter", "Esc". */
    private fun keyName(k: String) = when (k) {
        "up" -> "↑"; "down" -> "↓"; "left" -> "←"; "right" -> "→"; "enter" -> "Enter"; "esc" -> "Esc"; "space" -> "Space"; "tab" -> "Tab"
        else -> k
    }

    /**
     * Answers Grok's data-sharing banner the way that works (checked on devbox2's Grok 4.7,
     * 2026-11-13): with the input box empty, type /privacy and Enter, which opens "Settings ›
     * Coding data, retention, and training"; then move to Opt in or Opt out with the arrows and
     * press Enter. Returns a problem to show, or null.
     */
    private suspend fun answerGrokPrivacy(h: Herdr, paneId: String, optIn: Boolean, connection: Any? = null): String? {
        var screen = h.read(paneId, 60)
        if (com.billmongan.herdrdroid.herdr.detectGrokPrivacyDialog(screen) == null) {
            val left = com.billmongan.herdrdroid.herdr.grokInputText(screen)
                ?: return "Grok's input box isn't showing, so /privacy wasn't typed. Close what is open in Grok and try again."
            if (left.isNotEmpty()) return "Grok's input box already has text, so /privacy wasn't typed."
            answerAttempt.get()?.writing()
            h.typeAndEnter(paneId, "/privacy", connection, settleMillis = 700)
            delay(1500)
            screen = h.read(paneId, 60)
        }
        val dialog = com.billmongan.herdrdroid.herdr.detectGrokPrivacyDialog(screen)
            ?: return "Grok's privacy settings didn't open."
        val target = dialog.choices.firstOrNull { it.label == if (optIn) "Opt in" else "Opt out" } ?: return "Grok's privacy settings changed shape."
        val keys = com.billmongan.herdrdroid.herdr.menuKeys(dialog, target) ?: return "Grok's privacy settings have no highlighted choice."
        answerAttempt.get()?.writing()
        h.sendKeys(paneId, *keys.toTypedArray(), expectedConnection = connection)
        return null
    }

    /**
     * A typed answer to a "Type something." / "Other" option (1.4.0): move the highlight to that
     * option, verify the move, then type the text and press Enter. Without a known highlight,
     * leave the answer to the terminal instead of guessing where to type it.
     */
    internal fun answerTyped(target: CardTarget?, prompt: Prompt, choice: Choice?, text: String,
        /** 2.2.8: told why nothing was sent (the Questions view shows it on the entry). */
        feedback: ((String) -> Unit)? = null,
        delivered: () -> Unit,
    ) {
        if (target != null && target.server == current?.id && refuseUnconfirmedSend(target.pane.id, text, keysOnly = true)) {
            feedback?.invoke(hermesUnconfirmedNote)
            return
        }
        if (prompt.codexQueued) { answerCodexQueued(target, prompt, choice, text, feedback, delivered); return }
        if (prompt.compactAsk != null) { answerCompactAsk(target, prompt, choice, text, feedback, delivered); return }
        if (prompt.guardedShortcutApproval && !(prompt.recoveredClaudeAsk && prompt.isClaudeWriteInChoice(choice))) return
        val useClaudeWriteIn = prompt.claudeWriteIn != null ||
            (prompt.isClaudeWriteInChoice(choice) && prompt.shownParts().tabs.isNotEmpty() &&
                (prompt.claudeCheckboxAction == null || prompt.claudeWriteInMax > 0))
        if (useClaudeWriteIn) {
            editClaudeWriteIn(target, prompt, choice, text, feedback, delivered)
            return
        }
        // 2.2.15: Copilot's "Other" and Grok's write-in row, each by its own verified sequence.
        // Review finding 4: a row the model wrote ("None of the above") goes the 2.2.14 way; only Copilot's own
        // Other row, or any typed answer while its box is open, goes through the box.
        // PR #31 review 4: a Copilot ask never takes the generic typed fallback (text plus Enter on whatever row is
        // highlighted); [answerCopilotOther] refuses anything but its own Other row.
        if (prompt.copilotAsk) { answerCopilotOther(target, prompt, choice, text, feedback, delivered); return }
        if (prompt.grokAsk) { answerGrokWriteIn(target, prompt, choice, text, feedback, delivered); return }
        if (target?.pane?.agent == "agy" && choice?.label == "Write-in...") {
            answerAgyWriteIn(target, prompt, choice, text, feedback, delivered)
            return
        }
        if (prompt.hermesTypedClarify) {
            if (choice != null || text.isBlank() || text.any(Char::isISOControl)) return
            var guard: CardGuard? = null
            answerCardInput(target, prompt, text, delivered, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
                val liveGuard = guard ?: return@answerCardInput false
                if (!fresh.hermesTypedClarify) return@answerCardInput false
                sendCheckedCardInput(h, t.server, t.pane.id, fresh,
                    CardInput.Text(text, enter = true), liveGuard, t.connection, remembered = false)
                true
            }
            return
        }
        // OpenCode's question (2.1.2): only its own answer row takes text, opened by that row's digit.
        if (prompt.openCodeQuestionFrame != null) {
            if (prompt.openCodeCustom == null || choice?.keys != prompt.openCodeCustom) { flash("The current answer field could not be verified. Wait for the card to refresh and try again."); feedback?.invoke("The current answer field could not be verified. Wait for the card to refresh and try again."); return }
            var guard: CardGuard? = null
            answerCardInput(target, prompt, text, delivered, guarded = true, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
                typeOpenCodeCustom(h, t.pane.id, fresh, text, t.connection, t to guard) { h.readStyledViewport(t.pane.id, t.connection) }
            }
            return
        }
        // 2.2.17 (cheap review): OpenCode's permission row requires a visible choice and focus guard;
        // unbound text+Enter could activate the focused permission (including Allow once).
        if (prompt.openCodePermission && choice == null) {
            val why = "Not sent. Choose one of the permission buttons instead."
            flash(why); feedback?.invoke(why); return
        }
        // 2.2.12 (review of omp-ask2): text typed into Oh My Pi's approval box denies the tool, so it goes
        // only through the card's own labelled "Type to deny and steer" row, never unbound.
        if (prompt.ompApproval && choice == null) {
            val why = "Not sent. Use the Type to deny and steer row to type into this approval."
            flash(why); feedback?.invoke(why); return
        }
        // 2.2.12 (Bill: omp's form Ask showed as an odd "Ask" card): its one text field, or a reply instead.
        if (prompt.ompForm != null) { answerOmpForm(target, prompt, choice, text, feedback, delivered); return }
        // 2.2.12 (Codex's review): Oh My Pi's Ask takes typed text only in its Other row's empty field.
        // Unbound, the text would go in wherever the highlight is and Enter would submit that row; in a
        // field that already holds text, it would be added to it.
        if (prompt.ompAsk != null && (choice == null || !com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(choice.label) ||
                !com.billmongan.herdrdroid.herdr.OmpAsk.isFreeOther(choice.label))) {
            val why = if (choice == null) "Not sent. Choose Other to type an answer." else "Not sent. Other already holds text: clear it in the terminal first."
            flash(why); feedback?.invoke(why); return
        }
        // 2.2.12 (Codex's review of omp-ask2): the Other row takes one non-blank line, pasted without Enter.
        if (prompt.ompAsk != null && (text.isBlank() || text.any(Char::isISOControl))) {
            val why = "Not sent. Type one line of text."
            flash(why); feedback?.invoke(why); return
        }
        // 2.2.7: the moves and the typed answer each go under the check of the read just before them.
        var guard: CardGuard? = null
        var note: String? = null
        val spent = spendOnce(delivered)
        answerCardInput(target, prompt, text, spent, onGuard = { guard = it }, feedback = feedback, refusal = { note }) { h, t, fresh ->
            val id = t.pane.id
            var live = fresh
            // PR #31 review 3: Oh My Pi's Other takes moves, text and an Enter that submits; each one only under a
            // screen check. Herdr Core gives none (no occupant digest), so nothing is sent there, as on Copilot and Grok.
            val ompOther = prompt.ompAsk != null || fresh.ompAsk != null
            if (ompOther && guard == null) { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
            // 2.2.8: Oh My Pi's "type to deny and steer": the text goes straight into its approval box.
            if (choice?.keys == com.billmongan.herdrdroid.herdr.OMP_STEER && choice !in fresh.choices) return@answerCardInput false
            if (choice != null && choice.keys != com.billmongan.herdrdroid.herdr.OMP_STEER) {
                if (choice !in fresh.choices) return@answerCardInput false
                val move = moveKeys(fresh, choice) ?: return@answerCardInput false
                val needsCodexTab = fresh.codexQuestion && move.lastOrNull() == "tab"
                val nav = if (needsCodexTab) move.dropLast(1) else move
                if (nav.isNotEmpty()) {
                    sendCheckedCardInput(h, t.server, id, fresh, CardInput.Keys(nav), guard, t.connection, remembered = false)
                    delay(300)
                    val moved = t.freshAnswerGuarded(h, prompt) ?: return@answerCardInput false
                    if (moved.first.selected != choice.keys) return@answerCardInput false
                    if (ompOther && moved.second == null) { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
                    live = moved.first
                    guard = moved.second
                }
                if (needsCodexTab) {
                    sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(listOf("tab")), guard, t.connection, remembered = false)
                    delay(300)
                    val (paneNow, occNow) = h.cardPaneGuarded(id, t.connection) ?: return@answerCardInput false
                    if (!t.pane.sameCardOccupant(paneNow) || paneNow.scrollOffset != 0) return@answerCardInput false
                    val afterTabRaw = h.readStyledViewport(id, t.connection).takeUnless { it.isBlank() } ?: return@answerCardInput false
                    if (!com.billmongan.herdrdroid.herdr.codexNotesOpenFor(afterTabRaw, prompt)) return@answerCardInput false
                    guard = occNow?.let {
                        CardGuard(it, com.billmongan.herdrdroid.herdr.cardScreenDigest(afterTabRaw, paneNow.agent))
                    }
                }
                // 2.2.12: the text goes in only with the highlight on that very Other row, its field still empty.
                if (live.ompAsk != null) {
                    val focused = live.selected?.toIntOrNull()?.let { live.choices.getOrNull(it - 1) }
                    if (focused == null || focused != choice || !com.billmongan.herdrdroid.herdr.OmpAsk.isFreeOther(focused.label)) return@answerCardInput false
                }
            }
            if (live.ompAsk != null) {
                // 2.2.15 (captured Oh My Pi 19.3.0, keys.md 2215 additions): text goes straight onto the focused
                // Other row (no Space needed; a field opened by Space and still empty takes it too). Enter before
                // any text submits "(no answer)", so Enter waits for the read-back below.
                // Enter on an Other row submits whichever radio is set, so it goes only once a fresh read shows
                // that row focused, chosen, and holding exactly the text.
                val textProof = guard ?: run { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
                sendCheckedCardInput(h, t.server, id, live, CardInput.Text(text, enter = false), textProof, t.connection, remembered = false)
                delay(300)
                val asked = prompt.ompAsk
                val typed = t.freshAnswerGuarded(h, prompt, fits = { _, b ->
                    b.ompAsk?.questions == asked?.questions && !b.terminalReview
                }) ?: return@answerCardInput false
                val row = typed.first.selected?.toIntOrNull()?.let { typed.first.choices.getOrNull(it - 1) } ?: return@answerCardInput false
                val norm = { x: String -> x.trim().replace(Regex("""\s+"""), " ") }
                if (!com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(row.label) || norm(row.label) != "Other: " + norm(text)) return@answerCardInput false
                // The dialog's own radio (◉) must sit on that same row too: Enter submits the radio's choice.
                val st = typed.first.ompAsk ?: return@answerCardInput false
                val at = st.openAt ?: return@answerCardInput false
                if (st.answerAt.getOrNull(at) != (typed.first.selected?.toIntOrNull() ?: return@answerCardInput false) - 1 ||
                    st.answers.getOrNull(at)?.let(norm) != "Other: " + norm(text)) return@answerCardInput false
                val enterProof = typed.second ?: run { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
                sendSpendingEnter(h, t.server, id, typed.first, enterProof, t.connection, spent)
                return@answerCardInput true
            }
            if (live.openCodePermission && choice == null) return@answerCardInput false
            // 2.2.17 safe-answers: free text is never typed into a dialog the detector found.
            // Unbound text on a choice prompt would go in wherever the highlight is and Enter
            // would pick that row, so it is refused; a zero-choice prompt keeps the composer
            // path, and a typed row is answered above by its harness's own verified sequence.
            val freeText = if (choice == null) TypedFallback.freeTextPlan("", live, text) else null
            if (choice == null && freeText == null) {
                note = "Not sent. This question has options: tap one instead."
                return@answerCardInput false
            }
            sendCheckedCardInput(h, t.server, id, live, CardInput.Text(freeText ?: text, enter = true), guard, t.connection, remembered = false)
            true
        }
    }

    private fun answerCodexQueued(target: CardTarget?, shown: Prompt, choice: Choice?, text: String?,
        feedback: ((String) -> Unit)?, delivered: (() -> Unit)?) {
        val queued = com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
        val other = choice?.keys == queued.OTHER_KEYS
        if (choice == null || choice !in shown.choices || other && (text.isNullOrBlank() || text.any(Char::isISOControl)) || !other && text != null) {
            flash(queued.USAGE); feedback?.invoke(queued.USAGE); return
        }
        var guard: CardGuard? = null
        var note: String? = null
        answerCardInput(target, shown, text ?: choice.label, { delivered?.invoke() }, onGuard = { guard = it },
            feedback = feedback, refusal = { note }) { h, t, fresh ->
            val id = t.pane.id
            if (!fresh.codexQueued || choice !in fresh.choices) return@answerCardInput false
            val first = guard?.takeIf { it.screen.startsWith("r:") }
                ?: run { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
            fun current() = foreground && t.isCurrent(h)
            val io = queued.io(
                send = { input, g -> sendCheckedCardInput(h, t.server, id, fresh, input, g, t.connection, WritePermit(::current), false) },
                look = { if (current()) queued.look(h, id, t.connection) { t.pane.sameCardOccupant(it) } else null })
            note = queued.answer(fresh, choice, text, first, io)
            note == null
        }
    }

    /**
     * 2.2.19: an answer to a Claude question whose pane hides some options ([com.billmongan.herdrdroid.herdr.ClaudeCompactAsk]).
     * A stop says why in words that arm Chat's raw-key panel ([com.billmongan.herdrdroid.ui.ChatFallback.isRefusal]).
     */
    private fun answerCompactAsk(target: CardTarget?, shown: Prompt, choice: Choice?, text: String?,
        feedback: ((String) -> Unit)?, delivered: () -> Unit) {
        val compact = com.billmongan.herdrdroid.herdr.ClaudeCompactAsk
        val want = shown.compactAsk ?: return
        fun refuse(why: String) { flash(why); feedback?.invoke(why) }
        val goal = choice?.let(want::rowOf) ?: return refuse("Not sent. Choose an option, or Type something else to type an answer.")
        if ((goal == want.typedRow) != (text != null)) return refuse("Not sent. Type your answer for this choice.")
        if (text != null && (text.isBlank() || text.any(Char::isISOControl))) return refuse("Not sent. Type one line of text.")
        val answer = text ?: want.question.labels.getOrNull(goal - 1) ?: choice.label
        var guard: CardGuard? = null
        var note: String? = null
        // A multi-select's answers add up in the history, as its checkbox rows do.
        answerCardInput(target, shown, if (want.question.multi && goal <= want.typedRow) "[ ] $answer" else answer, delivered,
            onGuard = { guard = it }, feedback = feedback, refusal = { note }, fits = { a, b -> a.compactAsk == b.compactAsk },
            noted = goal != want.actionRow) { h, t, fresh ->
            val id = t.pane.id
            if (guard == null) { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
            fun current() = foreground && t.isCurrent(h)
            // The call as logged now: it stays the measure for every read of this answer.
            val ask = pendingClaudeAsk(t.server, id)
            val outcome = compact.answer(want, goal, text?.trim(), com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.Io(
                send = { input, g -> sendCheckedCardInput(h, t.server, id, fresh, input, g, t.connection, WritePermit(::current), false) },
                look = look@{
                    if (!current()) return@look null
                    val (live, occupant) = h.cardPaneGuarded(id, t.connection) ?: return@look null
                    if (occupant == null || !t.pane.sameCardOccupant(live) || live.scrollOffset != 0) return@look null
                    val raw = h.readStyledViewport(id, t.connection).takeUnless { it.isBlank() } ?: return@look null
                    val view = compact.view(raw, ask)
                    val screen = view?.let { com.billmongan.herdrdroid.herdr.cardGuardScreen(raw, it.region, live.agent) }
                        ?: com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, live.agent)
                    com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.Look(view, CardGuard(occupant, screen))
                },
                pause = submitReceiptPause))
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$id: question with hidden options, row $goal: ${if (outcome.sent) "taken" else "stopped"}")
            note = outcome.note
            if (outcome.sent) flash(outcome.note)
            outcome.sent
        }
    }

    /**
     * 2.2.12 (card hd2212-omp-ask-fix): Cancel on Oh My Pi's Ask. Its first Esc may only hand the keys to the
     * composer, so Esc goes, a fresh read follows, and the second Esc goes only when the same Ask is still
     * drawn, the highlight was on it before and is gone now (the composer holds the keys), and the pane is not
     * working (a second Esc there would interrupt the agent). Otherwise the card says to tap Cancel again.
     */
    private fun cancelOmpAsk(target: CardTarget?, prompt: Prompt, choice: Choice, feedback: ((String) -> Unit)?) {
        val asked = prompt.ompAsk ?: return
        fun same(a: Prompt, b: Prompt) = b.ompAsk?.questions == asked.questions && !b.terminalReview
        var guard: CardGuard? = null
        answerCardInput(target, prompt, choice.label, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
            if (choice !in fresh.choices) return@answerCardInput false
            val id = t.pane.id
            val focused = fresh.selected != null || fresh.ompAsk?.onSubmit == true
            sendCheckedCardInput(h, t.server, id, fresh, CardInput.Keys(listOf("esc")), guard, t.connection, remembered = false)
            delay(300)
            // The Ask is gone (or the screen is no longer it): the first Esc cancelled it.
            val next = t.freshAnswerGuarded(h, prompt, fits = ::same) ?: return@answerCardInput true
            val live = next.first
            // A second Esc only on a successful read of the same occupant that shows the pane not working.
            val quiet = h.cardPaneGuarded(id, t.connection)?.first?.let { p2 ->
                t.pane.sameCardOccupant(p2) && p2.status in setOf(Status.IDLE, Status.NEEDS_YOU, Status.DONE) } == true
            val working = !quiet
            val composerHolds = focused && live.selected == null && live.ompAsk?.onSubmit != true
            if (!composerHolds || working) {
                val why = "Ask still open; tap Cancel again when omp is idle"
                flash(why); feedback?.invoke(why)
                return@answerCardInput true
            }
            sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(listOf("esc")), next.second, t.connection, remembered = false)
            true
        }
    }

    /**
     * 2.2.15 (card hd2215-copilot-grok-freetext): Copilot's "Other" row. From the captures: the arrows move
     * the highlight to Other (its rows are unnumbered; a digit only moves it), which draws a second input
     * box; the text goes into that box; Enter submits it. Enter on Other before the text submits the row
     * highlighted before it, so it never goes until a fresh read shows the highlight on Other and the box
     * holding exactly the text. Each step goes under the check of the read just before it; the receipt is
     * the transcript's "└ <field>: <text>" under the newest "● Asked user" row.
     */
    private fun answerCopilotOther(target: CardTarget?, prompt: Prompt, choice: Choice?, rawText: String,
        feedback: ((String) -> Unit)?, delivered: () -> Unit) {
        val text = rawText.trim()
        fun refuse(why: String) { flash(why); feedback?.invoke(why) }
        if (choice == null || choice !in prompt.choices || !com.billmongan.herdrdroid.herdr.isCopilotOtherRow(prompt, choice)) {
            refuse("Not sent. Choose Other to type an answer."); return
        }
        if (text.isEmpty() || text.any(Char::isISOControl)) { refuse("Not sent. Type one line of text."); return }
        if (text == com.billmongan.herdrdroid.herdr.COPILOT_OTHER_PLACEHOLDER ||
            (prompt.freeTextMax > 0 && !com.billmongan.herdrdroid.herdr.freeTextFits(text, prompt.freeTextMax))) {
            refuse(FREE_TEXT_TOO_LONG); return
        }
        fun same(shown: Prompt, candidate: Prompt) = candidate.copilotAsk &&
            cardAnswerStillFits(shown.copy(copilotOtherInput = null, copilotOtherRows = null, freeTextMax = 0),
                candidate.copy(copilotOtherInput = null, copilotOtherRows = null, freeTextMax = 0))
        // PR #31 review 1: once the Enter went, the answer is spent on every path, a failed read after it included.
        val spent = spendOnce(delivered)
        var guard: CardGuard? = null
        var note: String? = null
        answerCardInput(target, prompt, text, spent, onGuard = { guard = it }, feedback = feedback, refusal = { note }, fits = ::same) { h, t, fresh ->
            val id = t.pane.id
            if (choice !in fresh.choices) return@answerCardInput false
            // Review finding 1: the box already holds exactly this answer (an earlier try stopped before its
            // Enter): Enter now, under this read's guard. Any other text there is somebody else's.
            // PR #31 review 6: exactly, as typed (only a proven wrap boundary may differ by one space); a box
            // whose text differs only in its spacing is somebody else's text, refused below, never submitted.
            val ready = fresh.selected == choice.keys && com.billmongan.herdrdroid.herdr.copilotBoxHolds(fresh, text)
            if (!ready && !fresh.copilotOtherInput.isNullOrEmpty()) { note = FREE_TEXT_FIELD_HOLDS_TEXT; return@answerCardInput false }
            var live = fresh
            // Codex's review 2: never without a screen check (Herdr Core gives no occupant digest).
            var proof: CardGuard = guard ?: run { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
            if (!ready && (live.selected != choice.keys || live.copilotOtherInput == null)) {
                val move = com.billmongan.herdrdroid.herdr.moveKeys(live, choice)?.takeIf { it.isNotEmpty() } ?: return@answerCardInput false
                sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(move), proof, t.connection, remembered = false)
                delay(300)
                val moved = t.freshAnswerGuarded(h, prompt, fits = ::same) ?: return@answerCardInput false
                if (moved.first.selected != choice.keys || moved.first.copilotOtherInput != "") return@answerCardInput false
                live = moved.first
                proof = moved.second ?: return@answerCardInput false
            }
            val typed = if (ready) live to proof else {
                if (live.freeTextMax > 0 && !com.billmongan.herdrdroid.herdr.freeTextFits(text, live.freeTextMax)) {
                    note = FREE_TEXT_TOO_LONG; return@answerCardInput false
                }
                sendCheckedCardInput(h, t.server, id, live, CardInput.Text(text, enter = false), proof, t.connection, remembered = false)
                delay(300)
                t.freshAnswerGuarded(h, prompt, fits = ::same)
            }
            val typedProof = typed?.second
            if (typed == null || typedProof == null || typed.first.selected != choice.keys ||
                // PR #31 re-review 1: a wrap boundary is accepted only when this send typed the text into the
                // box it read empty; a prefilled box (ready) must match on one row, exactly.
                !com.billmongan.herdrdroid.herdr.copilotBoxHolds(typed.first, text, typedHere = !ready)) {
                note = FREE_TEXT_NOT_READ_BACK; readAfter(t.server, id); return@answerCardInput false
            }
            sendSpendingEnter(h, t.server, id, typed.first, typedProof, t.connection, spent)
            afterFreeTextEnter(h, t, feedback, { note = it },
                receipt = { com.billmongan.herdrdroid.herdr.copilotAskReceipt(it, text) },
                changed = { after -> com.billmongan.herdrdroid.herdr.copilotAskUser(after).let { v -> v == null || v.input?.let { com.billmongan.herdrdroid.herdr.freeTextNorm(it) } != com.billmongan.herdrdroid.herdr.freeTextNorm(text) } })
        }
    }

    /** 2.2.15 (PR #31 review 1): [delivered] at most once, however many paths reach it. */
    private fun spendOnce(delivered: () -> Unit): () -> Unit {
        var done = false
        return { if (!done) { done = true; delivered() } }
    }

    /**
     * 2.2.15 (PR #31 review 1): a typed answer's one Enter. Once the write is acknowledged (or failed after the
     * check passed, so it may have gone in) the answer is spent at once: a read that fails afterwards (the
     * receipt poll, a reconnect) never leaves it to be sent again, to this question or a later one.
     */
    private suspend fun sendSpendingEnter(h: Herdr, server: String, id: String, fresh: Prompt,
        proof: CardGuard, connection: Any, spent: () -> Unit) {
        // PR #31 re-review 2: the transport marks a SendTrace just before the Enter's exec request goes out
        // (HerdrSsh.runMetered). A failure after that mark (a lost acknowledgement, reported as LinkDown with no
        // ExecResult, a timeout, a cancellation) may come after the Enter reached the pane, so the answer is
        // spent then too. Only a failure before the mark (the command never started), or the check's own
        // refusal (CardChanged / CardCheckFailed: nothing typed), leaves the draft for a later Send.
        // A trace of its own, so the moves and text sent before it don't count; the outer action's trace
        // (if any) is still told, as the transport would have told it.
        val outer = kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]
        val enterTrace = com.billmongan.herdrdroid.ssh.SendTrace()
        try {
            kotlinx.coroutines.withContext(enterTrace) {
                sendCheckedCardInput(h, server, id, fresh, CardInput.Keys(listOf("enter")), proof, connection, remembered = false)
            }
        } catch (e: Throwable) {
            if (enterTrace.started) outer?.started = true
            val refusedByCheck = e is com.billmongan.herdrdroid.herdr.CardChanged || e is CardCheckFailed
            if (e is DeliveryUncertain || enterTrace.started && !refusedByCheck) spent()
            throw e
        }
        if (enterTrace.started) outer?.started = true
        spent()
    }

    /**
     * 2.2.15 (review finding 2): after a typed answer's one Enter. The receipt, read for up to 2.4 s, confirms
     * it. Without the receipt, a read showing the dialog changed or gone (a wrapped receipt, the next of
     * several questions, a slow agent) still counts as sent: the draft is consumed (no second send of the
     * same words to the next question) and the note says the receipt wasn't seen. Only a dialog still
     * showing exactly the typed answer keeps the draft (the Enter did not take; a retry presses Enter alone).
     */
    private suspend fun afterFreeTextEnter(h: Herdr, t: CardTarget, feedback: ((String) -> Unit)?, note: (String) -> Unit,
        receipt: (String) -> Boolean, changed: (String) -> Boolean): Boolean {
        var moved = false
        repeat(8) {
            delay(300)
            val after = com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(h.readStyledViewport(t.pane.id, t.connection))
            if (after.isBlank()) return@repeat
            if (receipt(after)) return true
            if (changed(after)) moved = true
        }
        readAfter(t.server, t.pane.id)
        // Codex's review 4: Enter went, so the answer is spent either way (never offered for a second send);
        // only the note differs.
        val why = if (moved) FREE_TEXT_NO_RECEIPT else FREE_TEXT_STILL_SHOWN
        flash(why); feedback?.invoke(why)
        return true
    }

    /**
     * 2.2.15 (card hd2215-copilot-grok-freetext): Grok's write-in row. From the captures: "z" opens the
     * field ("z (●) ❯"), the text goes in, and Enter submits it. A digit there would be typed into the
     * field, so no digit is ever sent while it is open ([com.billmongan.herdrdroid.herdr.menuKeys]). Each
     * step goes under the check of the read just before it; the text is read back in the field before
     * Enter, and the receipt is the dialog (and Grok's "Waiting for answers" row) gone.
     */
    private fun answerGrokWriteIn(target: CardTarget?, prompt: Prompt, choice: Choice?, rawText: String,
        feedback: ((String) -> Unit)?, delivered: () -> Unit) {
        val text = rawText.trim()
        fun refuse(why: String) { flash(why); feedback?.invoke(why) }
        if (choice == null || choice !in prompt.choices || choice.keys != com.billmongan.herdrdroid.herdr.GROK_WRITE_IN) {
            refuse("Not sent. Choose Type your answer to type an answer."); return
        }
        if (text.isEmpty() || text.any(Char::isISOControl)) { refuse("Not sent. Type one line of text."); return }
        // Grok submits the whole form on a typed answer's Enter (capture 25): a typed answer only on its last question.
        if (prompt.grokStep?.let { it.first < it.second } == true) { refuse(GROK_TYPE_ON_LAST); return }
        if (text == com.billmongan.herdrdroid.herdr.GROK_WRITE_IN_LABEL || text == "❯" ||
            (prompt.freeTextMax > 0 && !com.billmongan.herdrdroid.herdr.freeTextFits(text, prompt.freeTextMax))) {
            refuse(FREE_TEXT_TOO_LONG); return
        }
        fun same(shown: Prompt, candidate: Prompt) = candidate.grokAsk &&
            cardAnswerStillFits(shown.copy(grokWriteIn = null, selected = null, freeTextMax = 0), candidate.copy(grokWriteIn = null, selected = null, freeTextMax = 0))
        // PR #31 review 1: once the Enter went, the answer is spent on every path, a failed read after it included.
        val spent = spendOnce(delivered)
        var guard: CardGuard? = null
        var note: String? = null
        answerCardInput(target, prompt, text, spent, onGuard = { guard = it }, feedback = feedback, refusal = { note }, fits = ::same) { h, t, fresh ->
            val id = t.pane.id
            if (choice !in fresh.choices) return@answerCardInput false
            // Review finding 1: the field already holds exactly this answer: Enter now, under this read's guard.
            val ready = fresh.selected == choice.keys && fresh.grokWriteIn == text
            if (!ready && !fresh.grokWriteIn.isNullOrEmpty()) { note = FREE_TEXT_FIELD_HOLDS_TEXT; return@answerCardInput false }
            var live = fresh
            // Codex's review 2: never without a screen check (Herdr Core gives no occupant digest).
            var proof: CardGuard = guard ?: run { note = FREE_TEXT_NO_CHECK; return@answerCardInput false }
            if (!ready && live.grokWriteIn == null) {
                sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(listOf("z")), proof, t.connection, remembered = false)
                delay(300)
                val opened = t.freshAnswerGuarded(h, prompt, fits = ::same) ?: return@answerCardInput false
                if (opened.first.grokWriteIn != "" || opened.first.selected != choice.keys) return@answerCardInput false
                live = opened.first
                proof = opened.second ?: return@answerCardInput false
            }
            val typed = if (ready) live to proof else {
                if (live.freeTextMax > 0 && !com.billmongan.herdrdroid.herdr.freeTextFits(text, live.freeTextMax)) {
                    note = FREE_TEXT_TOO_LONG; return@answerCardInput false
                }
                sendCheckedCardInput(h, t.server, id, live, CardInput.Text(text, enter = false), proof, t.connection, remembered = false)
                delay(300)
                t.freshAnswerGuarded(h, prompt, fits = ::same)
            }
            val typedProof = typed?.second
            if (typed == null || typedProof == null || typed.first.grokWriteIn != text || typed.first.selected != choice.keys) {
                note = FREE_TEXT_NOT_READ_BACK; readAfter(t.server, id); return@answerCardInput false
            }
            sendSpendingEnter(h, t.server, id, typed.first, typedProof, t.connection, spent)
            val asked = typed.first.question
            afterFreeTextEnter(h, t, feedback, { note = it },
                receipt = { com.billmongan.herdrdroid.herdr.grokAskAnswered(it) },
                changed = { after -> com.billmongan.herdrdroid.herdr.grokAskQuestion(after).let { g -> g == null || g.question != asked || g.grokWriteIn != text } })
        }
    }

    private fun answerAgyWriteIn(target: CardTarget, prompt: Prompt, choice: Choice, text: String,
        feedback: ((String) -> Unit)?, delivered: () -> Unit,
    ) {
        if (text.isBlank() || text.any(Char::isISOControl)) return
        val id = target.pane.id
        val question = prompt.question.replaceFirst(Regex("""^Question \d+/\d+: """), "")
        var guard: CardGuard? = null
        answerCardInput(target, prompt, text, delivered, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
            val firstGuard = guard ?: return@answerCardInput false
            val moves = moveKeys(fresh, choice) ?: return@answerCardInput false
            fun key(vararg keys: String) = CardInput.Keys(keys.toList())
            suspend fun send(input: CardInput, proof: CardGuard) {
                answerAttempt.get()?.writing()
                h.sendCardInput(id, input, proof, t.connection,
                    WritePermit { foreground && t.isCurrent(h) })
            }
            suspend fun snapshot(): String? {
                if (!foreground || !t.isCurrent(h)) return null
                val (pane, occupant) = h.cardPaneGuarded(id, t.connection) ?: return null
                if (occupant != firstGuard.occupant || !t.pane.sameCardOccupant(pane) || pane.scrollOffset != 0) return null
                return h.readStyledViewport(id, t.connection).takeIf { t.isCurrent(h) && foreground }
            }
            fun proof(raw: String) = CardGuard(firstGuard.occupant,
                com.billmongan.herdrdroid.herdr.cardScreenDigest(raw, "agy"))
            fun writeIn(raw: String): String? {
                val p = com.billmongan.herdrdroid.herdr.agySubagentQuestion(raw) ?: return null
                if (p.question != question || p.shownParts().details != fresh.choices.map { it.label }) return null
                val rows = p.region.orEmpty().map(String::trim)
                val field = rows.indexOf("Your answer:")
                if (field <= 0 || !rows[field - 1].startsWith("> ${choice.keys}. Write-in...") ||
                    rows.lastOrNull() != "enter Submit · esc Back") return null
                return rows.subList(field + 1, rows.lastIndex).joinToString("\n")
            }
            fun receipt(raw: String): Boolean {
                val rows = com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(raw).lines()
                return rows.zipWithNext().any { (q, a) -> q.trim() == "? $question" && a.trim() == "> $text" }
            }
            var focusedGuard = firstGuard
            if (moves.isNotEmpty()) {
                send(CardInput.Keys(moves), firstGuard)
                delay(300)
                val (focused, verified) = t.freshAnswerGuarded(h, prompt) ?: return@answerCardInput false
                if (focused.selected != choice.keys || verified?.occupant != firstGuard.occupant) return@answerCardInput false
                focusedGuard = verified
            }
            send(key("enter"), focusedGuard)
            delay(300)
            val open = snapshot() ?: return@answerCardInput false
            if (writeIn(open) != "" || receipt(open)) return@answerCardInput false
            send(CardInput.Text(text, enter = false), proof(open))
            delay(300)
            val typed = snapshot() ?: return@answerCardInput false
            if (writeIn(typed) != text) return@answerCardInput false
            send(key("enter"), proof(typed))
            repeat(5) {
                val after = snapshot()
                if (after != null && receipt(after) && com.billmongan.herdrdroid.herdr.agySubagentQuestion(after) == null)
                    return@answerCardInput true
                delay(300)
            }
            readAfter(t.server, id)
            false
        }
    }

    private fun editClaudeWriteIn(target: CardTarget?, prompt: Prompt, choice: Choice?, rawText: String,
        feedback: ((String) -> Unit)?, delivered: () -> Unit) {
        // Compare and send one canonical form, so the preflight and the readback agree.
        val text = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFC)
        fun nfc(v: String?) = v?.let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }
        if (choice == null || choice !in prompt.choices || !prompt.isClaudeWriteInChoice(choice) ||
            text.isBlank() || text.any(Char::isISOControl)) {
            val message = "Not sent. Choose Type your answer and enter one line."
            flash(message); feedback?.invoke(message)
            return
        }
        // Refuse before any key is sent: a value the parser cannot read back (it equals the empty-field
        // placeholder, or is too long for one row in UTF-16 units or terminal columns) would clear the
        // old answer and then fail the final check.
        if (com.billmongan.herdrdroid.herdr.isClaudeTypeSomethingLabel(text) || text != text.trim() ||
            (prompt.claudeWriteIn != null && (prompt.claudeWriteInMax <= 0 ||
                com.billmongan.herdrdroid.herdr.claudeWriteInUnits(text) > prompt.claudeWriteInMax))) {
            val message = "That answer is too long or matches the editor placeholder. Shorten or rephrase it and try again."
            flash(message); feedback?.invoke(message)
            return
        }
        var guard: CardGuard? = null
        var noteOut: String? = null
        answerCardInput(target, prompt, text, delivered, onGuard = { guard = it }, feedback = feedback, refusal = { noteOut }) { h, t, fresh ->
            var live = fresh
            var proof = guard ?: return@answerCardInput false
            val occupant = proof.occupant
            val id = t.pane.id
            suspend fun send(input: CardInput) {
                sendCheckedCardInput(h, t.server, id, live, input, proof, t.connection,
                    WritePermit { foreground && !locked && t.isCurrent(h) }, remembered = false)
            }
            var latestViewport = ""
            fun sameField(shown: Prompt, candidate: Prompt): Boolean {
                val old = shown.maskClaudeWriteIn(choice.keys).withSpanOf(shown)
                val new = candidate.maskClaudeWriteIn(choice.keys).withSpanOf(candidate)
                return cardAnswerStillFits(old, new) || claudeChatAnswerFits(old, new)
            }
            suspend fun verify(value: String?): Boolean {
                // hd2219 (Bill: "it says it can't verify the question"): Claude may not have redrawn 300 ms after a key,
                // so the field is read again, a little later, before the answer is refused.
                var read: Pair<Prompt, CardGuard?>? = null
                for (attempt in 0..answerRereads) {
                    delay(if (attempt == 0) 300 else answerRereadMs)
                    // Locked during the wait or the read: the answer stops here, with no further key or text.
                    if (locked) return false
                    read = t.freshAnswerGuarded(h, prompt, onViewport = { latestViewport = it }, fits = { shown, candidate ->
                        nfc(candidate.claudeWriteIn) == nfc(value) && candidate.claudeWriteInFocused && candidate.selected == choice.keys &&
                            sameField(shown, candidate)
                    })
                    if (read != null || !foreground || !t.isCurrent(h)) break
                }
                if (locked) return false
                val (next, checked) = read ?: return false
                if (checked == null || checked.occupant != occupant) return false
                live = next
                proof = checked
                return true
            }
            val previous = prompt.claudeWriteIn
            // Write phases. A phase is marked when its send returned, or threw something that does not
            // prove nothing was typed (an uncertain delivery). A definite refusal (the card check
            // refused or failed before any key) marks nothing, so recovery never acts on a state that
            // only somebody else's edit could have produced.
            var clearSent = false
            var pasteSent = false
            fun refusedBeforeInput(e: Exception) = com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput(e) ||
                e is HermesSessionUnconfirmed
            suspend fun phase(input: CardInput, mark: () -> Unit) {
                try { send(input) } catch (e: kotlinx.coroutines.CancellationException) { mark(); throw e }
                catch (e: Exception) { if (!refusedBeforeInput(e)) mark(); throw e }
                mark()
            }
            val differs = "Not sent. The answer field may have changed; check the current card before answering."
            // Restore or refuse. Only states our own writes can account for are touched (the previous
            // answer, our replacement, or an emptied field); anything else is somebody else's text.
            suspend fun restore(): String {
                if (!clearSent && !pasteSent) return "Not sent. Nothing was changed; check the current card before answering."
                if (!foreground || locked || !t.isCurrent(h)) return differs
                val (next, checked) = t.freshAnswerGuarded(h, prompt, fits = { shown, candidate ->
                    candidate.claudeWriteInFocused && candidate.selected == choice.keys &&
                        sameField(shown, candidate)
                }) ?: return differs
                if (checked == null || checked.occupant != occupant) return differs
                live = next
                proof = checked
                val now = nfc(live.claudeWriteIn)
                if (now == nfc(previous)) return "Not sent. The previous answer is unchanged."
                if (now == text && pasteSent) {
                    send(CardInput.Keys(listOf("ctrl+u")))
                    if (!verify(null)) return differs
                } else if (now != null) {
                    return "Not sent. The field holds other text now, so it was left as it is; check the current card."
                }
                if (previous != null) send(CardInput.Text(previous, enter = false))
                return if (verify(previous)) "Not sent. The previous answer was put back unchanged." else differs
            }
            suspend fun fail(): Boolean {
                noteOut = try { restore() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { differs }
                return false
            }
            var enterSent = false
            try {
                if (live.selected != choice.keys || !live.claudeWriteInFocused) {
                    val keys = moveKeys(live, choice)?.takeIf { it.isNotEmpty() } ?: return@answerCardInput false
                    send(CardInput.Keys(keys))
                    if (!verify(previous)) return@answerCardInput false
                }
                if (live.claudeWriteInMax <= 0 ||
                    com.billmongan.herdrdroid.herdr.claudeWriteInUnits(text) > live.claudeWriteInMax) return@answerCardInput false
                if (previous != null) {
                    phase(CardInput.Keys(listOf("ctrl+u"))) { clearSent = true }
                    if (!verify(null)) return@answerCardInput fail()
                }
                phase(CardInput.Text(text, enter = false)) { pasteSent = true }
                if (!verify(text)) return@answerCardInput fail()
                if (live.claudeCheckboxAction != null) {
                    // Claude checks this row on typing. Enter here would toggle it back off.
                    val checked = live.choices.singleOrNull { it.keys == choice.keys }
                    return@answerCardInput if (checked != null && !checked.label.startsWith("[ ]")) true else fail()
                }
                enterSent = true
                send(CardInput.Keys(listOf("enter")))
                clearSent = false
                pasteSent = false
                if (prompt.shownParts().tabs.isNotEmpty() &&
                    !t.readClaudeStepAnswer(h, prompt, choice, latestViewport, verifiedWriteIn = text)) {
                    noteOut = "The terminal did not confirm the answer. Check it before sending again."
                    return@answerCardInput false
                }
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: DeliveryUncertain) {
                // Enter may have gone through; do not touch the field. Earlier uncertain writes are reported.
                if ((clearSent || pasteSent) && !enterSent) fail() else throw e
                false
            } catch (e: Exception) {
                if ((!clearSent && !pasteSent) || (enterSent && !refusedBeforeInput(e))) throw e
                fail()
            }
        }
    }

    /**
     * 2.2.12: Oh My Pi's form Ask ([com.billmongan.herdrdroid.herdr.OmpAsk.form]). "Type a new <field>":
     * the focus goes to the field (Up from Submit, checked), Ctrl+E Ctrl+U empty it, a fresh read must
     * show it focused and empty, then the text and Enter (which submits the one-field form). "Skip": Esc
     * hands the keys to the composer, a fresh read must show the same form with no focus, then the text
     * and Enter go to the composer, which skips the form. Each step under the check of the read before it.
     */
    private fun answerOmpForm(target: CardTarget?, prompt: Prompt, choice: Choice?, text: String,
        feedback: ((String) -> Unit)?, delivered: () -> Unit) {
        val omp = com.billmongan.herdrdroid.herdr.OmpAsk
        fun refuse(why: String) { flash(why); feedback?.invoke(why) }
        val form = prompt.ompForm ?: return
        if (choice == null || choice !in prompt.choices || choice.keys !in setOf(omp.FORM_EDIT, omp.FORM_SKIP)) {
            refuse("Not sent. Choose the field or Skip to type."); return
        }
        if (text.isBlank() || text.any(Char::isISOControl)) { refuse("Not sent. Type one line of text."); return }
        // The same form, whatever its focus and value show now.
        fun same(a: Prompt, b: Prompt) = b.ompForm?.let { it.title == form.title && it.field == form.field } == true && !b.terminalReview
        var guard: CardGuard? = null
        answerCardInput(target, prompt, text, delivered, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
            val id = t.pane.id
            var live = fresh
            suspend fun step(keys: List<String>, ok: (Prompt) -> Boolean): Boolean {
                sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(keys), guard, t.connection, remembered = false)
                delay(300)
                val next = t.freshAnswerGuarded(h, prompt, fits = ::same) ?: return false
                if (!ok(next.first)) return false
                live = next.first; guard = next.second
                return true
            }
            if (!same(prompt, live)) return@answerCardInput false
            if (choice.keys == omp.FORM_EDIT) {
                if (live.selected == omp.FORM_SUBMIT && !step(listOf("up")) { it.selected == omp.FORM_EDIT }) return@answerCardInput false
                if (live.selected != omp.FORM_EDIT) return@answerCardInput false
                if (live.ompForm?.value?.isNotEmpty() == true &&
                    !step(listOf("ctrl+e", "ctrl+u")) { it.selected == omp.FORM_EDIT && it.ompForm?.value?.isEmpty() == true }) return@answerCardInput false
            } else {
                // The form already shows no focus: the composer holds the keys, and a second Esc could do more.
                if (live.selected != null && !step(listOf("esc")) { it.selected == null }) return@answerCardInput false
            }
            sendCheckedCardInput(h, t.server, id, live, CardInput.Text(text, enter = true), guard, t.connection, remembered = false)
            true
        }
    }

    /**
     * Types [text] as the answer to OpenCode's question [fresh] (2.1.2): its "Type your own answer"
     * digit opens the answer row, a fresh read [reread] must show that row open for the same
     * question, and only then the text goes in with Enter. False when nothing could be typed (the
     * digit may then have opened the row; the text never goes anywhere else).
     */
    private suspend fun typeOpenCodeCustom(h: Herdr, paneId: String, fresh: Prompt, text: String, connection: Any?,
        /** 2.2.7 (Grok's review): from a card, the digit and the text each go under the check of the read before them. */
        card: Pair<CardTarget, CardGuard?>? = null,
        reread: suspend () -> String?): Boolean {
        val digit = fresh.openCodeCustom ?: return false
        val answer = text.trim()
        if (answer.isEmpty() || answer.any { it == '\n' || it == '\r' } || fresh.openCodeQuestionFrame == null) return false
        var textGuard: CardGuard? = null
        val after: String
        if (card != null) {
            val (t, guard) = card
            sendCheckedCardInput(h, t.server, paneId, fresh, CardInput.Keys(listOf(digit)), guard, t.connection, remembered = false)
            delay(300)
            val (live, occupant) = h.cardPaneGuarded(paneId, t.connection) ?: return false
            if (!t.pane.sameCardOccupant(live)) return false
            after = h.readStyledViewport(paneId, t.connection).takeUnless { it.isBlank() } ?: return false
            textGuard = occupant?.let { CardGuard(it, com.billmongan.herdrdroid.herdr.cardScreenDigest(after, live.agent)) }
        } else {
            h.sendKeys(paneId, digit, expectedConnection = connection)
            delay(300)
            after = runCatching { reread() }.getOrNull()?.takeUnless { it.isBlank() } ?: return false
        }
        val open = com.billmongan.herdrdroid.herdr.openCodeQuestionEditing(after)
        if (open == null || open.filterNot(Char::isWhitespace) != fresh.question.filterNot(Char::isWhitespace)) {
            com.billmongan.herdrdroid.diag.DiagLog.log("answer", "$paneId: OpenCode's answer row didn't open for the same question; nothing typed")
            return false
        }
        if (card != null) sendCheckedCardInput(h, card.first.server, paneId, fresh,
            CardInput.Text(answer, enter = true), textGuard, card.first.connection, remembered = false)
        else h.typeAndEnter(paneId, answer, connection)
        return true
    }

    fun answer(paneId: String, keys: String, pressEnter: Boolean, sent: () -> Unit = {}) {
        if (refuseUnconfirmedSend(paneId, keys)) return
        act(paneId, "Couldn't answer", input = true) { h ->
            if (pressEnter) h.typeAndEnter(paneId, keys) else h.sendText(paneId, keys)
            sent()
            readPane(paneId)
            refreshPanes()
        }
    }

    // ---- Usage limits -----------------------------------------------------------------------

    private fun startQuotaChecks() {
        if (quotaJob?.isActive == true) return
        quotaJob = viewModelScope.launch {
            delay(300)
            while (isActive) {
                // 2.1.4: a usage dialog the app left open is closed before anything else.
                if (canPoll) runCatching { retryLeftOpenUsage() }
                if (showQuotas && canPoll) runCatching { quotaRound(QuotaAsk()) }
                delay(30_000)
            }
        }
    }

    /** Loads ~/.local/state/herdrdroid/context-use.json when opening an agent pane if stale or unset. */
    fun refreshContextIfNeeded() {
        val client = herdr ?: return
        val serverId = current?.id ?: return
        val now = System.currentTimeMillis()
        if (link != Link.CONNECTED || now - lastContextTry < 30 * 60_000L) return
        viewModelScope.launch {
            lastContextTry = now
            val read = quietly { it.contextUse() }
            if (herdr === client && current?.id == serverId && read != null) contextUse = read
        }
    }

    /** The refresh button: check again now, but not more than once every two minutes per agent. */
    fun refreshQuotasSoon(force: Boolean = true) {
        if (!showQuotas || herdr == null) return
        viewModelScope.launch { runCatching { quotaRound(QuotaAsk(force)) } }
    }

    /**
     * The agent in [paneId] was opened, or with null the app came back to the front: usage last asked for over two
     * minutes ago is due again. The screen shows what is in memory and never waits for this: it starts once the open
     * chat's first read is done, asks only for the opened agent, and gives up when that read takes too long.
     */
    internal fun refreshQuotasOnReturn(paneId: String? = null) {
        quotaReturnJob?.cancel()
        quotaReturnJob = viewModelScope.launch {
            repeat(40) {
                val open = (screen as? Screen.Agent)?.paneId
                if (paneId != null && open != paneId) return@launch
                if (open == null || (paneViewSettled && (!hasTranscriptReader(open) || transcriptAnsweredVisit == paneVisit || transcriptGaveUp))) {
                    val only = if (paneId == null) null else QuotaProfiles.key(pane(paneId)?.agent) ?: return@launch
                    // A job of its own: opening another agent ends the wait, never a round that has started.
                    if (showQuotas) viewModelScope.launch { runCatching { quotaRound(QuotaAsk(soon = true, only = only?.let(::setOf))) } }
                    return@launch
                }
                delay(500)
            }
        }
    }

    /** The saved quota report for the drawer; its figures also go to every other place that shows them. */
    internal suspend fun savedQuotaReport(): com.billmongan.herdrdroid.quota.QuotaReport {
        val client = herdr ?: return com.billmongan.herdrdroid.quota.QuotaReport()
        val serverId = current?.id
        val report = client.readQuotaReport()
        if (serverId != null && herdr === client && current?.id == serverId) takeQuotas(serverId, report.readings)
        return report
    }

    /** Keeps each of [new] that was read later than the one shown now. */
    private fun takeQuotas(serverId: String, read: Map<String, QuotaReading>) {
        val new = read.mapValues { (_, r) -> r.resetsInZone(hostTzs[serverId]) }
        val before = quotas
        val next = before.withNewest(new, System.currentTimeMillis())
        if (next == before) return
        quotas = next
        prefs.saveQuotas(serverId, next)
        new.forEach { (key, r) -> if (next[key] == r && before[key] != r) recordQuota(serverId, key, r) }
    }

    /** Refresh due usage from CLI reports and visible footers, never from typed commands. */
    private suspend fun quotaRound(ask: QuotaAsk) {
        val client = herdr ?: return
        if (quotaRunning === client) { quotaNext = quotaNext?.plus(ask) ?: ask; return }
        quotaRunning = client
        quotaNext = null
        try {
            var next: QuotaAsk? = ask
            while (next != null && herdr === client) {
                runQuotaRound(next)
                if (quotaRunning !== client) return
                next = quotaNext; quotaNext = null
            }
        } finally {
            if (quotaRunning === client) { quotaRunning = null; quotaNext = null }
        }
    }

    /** [force]: the refresh button. [soon]: an agent was opened or the app came back. [only]: these agents, null for all. */
    private data class QuotaAsk(val force: Boolean = false, val soon: Boolean = false, val only: Set<String>? = null) {
        operator fun plus(o: QuotaAsk) = QuotaAsk(force || o.force, soon || o.soon, if (only == null || o.only == null) null else only + o.only)
    }

    /** Due by the newest of the last try and the shown reading (a startup check or an earlier session counts). */
    private fun quotaDue(agentKey: String, agent: String?, ask: QuotaAsk, now: Long): Boolean {
        val profile = QuotaProfiles.forAgent(agent)?.takeIf { it.hasPassiveSource } ?: return false
        if (ask.only != null && agentKey !in ask.only) return false
        // A source without an answer for this account is not asked again on every open.
        if (ask.soon && !ask.force && now - (lastQuotaEmpty["${current?.id}/$agentKey"] ?: 0L) < 30 * 60_000L) return false
        val last = maxOf(lastQuotaTry[agentKey] ?: 0L, quotas[agentKey]?.at ?: 0L)
        return now - last > if (ask.force || ask.soon) 2 * 60_000L else profile.everyMinutes * 60_000L
    }

    private suspend fun runQuotaRound(ask: QuotaAsk) {
        val serverId = current?.id ?: return
        // A limit that has reset, or a reading too old to mean anything, leaves the screen at once.
        val still = quotas.current(System.currentTimeMillis())
        if (still != quotas) quotas = still
        val client = herdr ?: return
        val now = System.currentTimeMillis()
        // The panes in memory say whether anything is due, before any read. A round for an opened agent goes by them
        // alone; the others read the list again first.
        val due = panes.isEmpty() || panes.any { p -> QuotaProfiles.key(p.agent)?.let { quotaDue(it, p.agent, ask, now) } == true }
        val fresh = if (!due || ask.soon && !ask.force) panes.takeIf { due }.orEmpty() else {
            val readConnection = client.connectionIdentity
            val sequence = ++paneInventorySequence
            val snap = quietly { it.paneSnapshot() } ?: return
            if (herdr !== client || current?.id != serverId || client.connectionIdentity !== readConnection ||
                sequence < appliedPaneInventorySequence) return
            appliedPaneInventorySequence = sequence
            publishForegroundInventory(serverId, snap.panes, snap.complete)
        }
        // Agents with no reading yet first, then the oldest readings.
        val byAgent = fresh.mapNotNull { p -> QuotaProfiles.key(p.agent)?.let { it to p } }.groupBy({ it.first }, { it.second })
            .entries.sortedBy { quotas[it.key]?.at ?: 0L }
        // Every agent is checked at once, each in its own pane, so all usage shows in about
        // the time one check takes.
        val jobs = mutableListOf<Job>()
        for ((agentKey, list) in byAgent) {
            jobs += viewModelScope.launch {
                val profile = QuotaProfiles.forAgent(list.first().agent) ?: return@launch
                if (!quotaDue(agentKey, list.first().agent, ask, now) || !canPoll || herdr !== client) return@launch
                val unanswered = client.pollsWithoutAnswer
                val reading = quietly { it.readQuota(list.map { pane -> pane.id }, profile) }
                if (current?.id != serverId) return@launch
                lastQuotaTry[agentKey] = now
                if (reading != null) { lastQuotaEmpty.remove("$serverId/$agentKey"); takeQuotas(serverId, mapOf(agentKey to reading)) }
                else if (client.pollsWithoutAnswer == unanswered) lastQuotaEmpty["$serverId/$agentKey"] = now
            }
        }
        jobs.joinAll()
        if (herdr === client && ask.only == null) quotasAsked = serverId
        // 2.2.12: context use rides the same cadence (every 30 minutes, or the two-minute floor on a refresh).
        val lastCtx = lastContextTry
        if (canPoll && current?.id == serverId && now - lastCtx > (if (ask.force) 2 * 60_000L else 30 * 60_000L)) {
            lastContextTry = now
            val read = quietly { it.contextUse() }
            if (current?.id == serverId && read != null) contextUse = read
        }
    }

    fun quotaFor(pane: Pane?): QuotaReading? = quotaFor(current?.id.orEmpty(), pane, isCurrent = true)

    /**
     * What is known now of the account [pane]'s agent uses on [serverId]: the live reading when that server is the
     * open one, else its stored copy. Null when the agent has no profile. 2.2.20: on a server with the saved quota
     * report, an agent nobody could read has an empty reading, so no other figure stands in for it; and none does
     * before the first check of the open server is done, so a figure never changes its meaning on screen.
     */
    internal fun quotaFor(serverId: String, pane: Pane?, isCurrent: Boolean): QuotaReading? {
        val profile = QuotaProfiles.forAgent(pane?.agent)?.takeIf { showQuotas } ?: return null
        val now = System.currentTimeMillis()
        val all = if (isCurrent) quotas else serverQuotas[serverId].orEmpty()
        return all[profile.agents.first()]?.current(now) ?: QuotaReading(now, emptyList()).takeIf {
            (isCurrent && quotasAsked != serverId) || all.any { (key, r) -> QuotaProfiles.forAgent(key)?.reportOnly == true && r.current(now) != null }
        }
    }

    // ---- 0.4.0: alerts, other servers, queue, files ------------------

    var watching by mutableStateOf(prefs.watching)
        private set
    var watchOthers by mutableStateOf(prefs.watchOthers)
        private set
    var alertDone by mutableStateOf(prefs.alertDone)
        private set
    var darkPalette by mutableStateOf(runCatching { DarkPalette.valueOf(prefs.darkPalette) }.getOrDefault(DarkPalette.STANDARD))
        private set
    private val unlockedThisSession = mutableSetOf<String>()
    private val lastStatus = mutableMapOf<Pair<String, String>, Status>()
    internal var fleet: Fleet? = null
    private var watchJob: Job? = null
    private var pendingOpen: String? = null

    /** What the other watched servers' agents are doing, by server id. */
    val fleetStates: Map<String, FleetState> get() = fleet?.states ?: emptyMap()

    var lightPalette by mutableStateOf(runCatching { com.billmongan.herdrdroid.ui.LightPalette.valueOf(prefs.lightPalette) }.getOrDefault(com.billmongan.herdrdroid.ui.LightPalette.STANDARD))
        private set

    fun chooseLightPalette(p: com.billmongan.herdrdroid.ui.LightPalette) {
        lightPalette = p
        prefs.lightPalette = p.name
    }

    // -- Usage over time ---------------------------------------------------------------------------

    /** One reading for the chart: when, and each limit's percent used. */
    data class QuotaPoint(val at: Long, val used: Map<String, Double>)

    /** Keeps each agent's readings for eight days (at most 400) for the usage charts. */
    private fun recordQuota(serverId: String, agentKey: String, r: QuotaReading) =
        recordQuotaHistory(getApplication(), prefs, servers, alertUsage, serverId, agentKey, r)



    var timedDefaultEnabled by mutableStateOf(prefs.timedDefaultEnabled)
        private set
    var timedDefaultMinutes by mutableStateOf(prefs.timedDefaultMinutes)
        private set
    /** (entry.key, entry.generation) instances the user chose to keep waiting ("Keep waiting"); Compose-observable. */
    private var timedDefaultVetoed by mutableStateOf(emptySet<Pair<String, Long>>())
    /** (entry.key, entry.generation) instances already attempted by a timed-default tick, so a refusal or highlight move never re-fires. */
    private var timedDefaultAttempted by mutableStateOf(emptySet<Pair<String, Long>>())

    fun changeTimedDefaultEnabled(on: Boolean) {
        timedDefaultEnabled = on
        prefs.timedDefaultEnabled = on
        if (!on) {
            timedDefaultVetoed = emptySet()
            timedDefaultAttempted = emptySet()
        }
    }

    fun changeTimedDefaultMinutes(minutes: Long) {
        timedDefaultMinutes = minutes.coerceAtLeast(1L)
        prefs.timedDefaultMinutes = timedDefaultMinutes
    }

    /** Vetoes [key]'s current question instance ([generation]) from the timed default ("Keep waiting"). */
    fun vetoTimedDefault(
        key: String,
        generation: Long? = questionsFeed.aggregator.entry(key)?.generation
            ?: questionsFeed.entries.firstOrNull { it.key == key }?.generation,
    ) {
        val gen = generation ?: return
        timedDefaultVetoed = timedDefaultVetoed + (key to gen)
    }

    private fun timedDefaultSuppressedKeys(entries: List<com.billmongan.herdrdroid.questions.QuestionEntry>): Set<String> {
        val vetoed = timedDefaultVetoed
        val attempted = timedDefaultAttempted
        return entries.mapNotNull { e ->
            val id = e.key to e.generation
            if (id in vetoed || id in attempted) e.key else null
        }.toSet()
    }

    /** Milliseconds until [entry] is due a timed pick, or null when it never is (including vetoed/attempted). */
    fun timedDefaultRemainingMs(entry: com.billmongan.herdrdroid.questions.QuestionEntry): Long? =
        com.billmongan.herdrdroid.questions.timedDefaultRemainingMs(
            entry, System.currentTimeMillis(), timedDefaultMinutes, timedDefaultEnabled,
            timedDefaultSuppressedKeys(listOf(entry)))

    /**
     * The 15 s tick's timed-default pass: answer each due entry's recommended choice through the
     * same per-entry path a tap uses, re-checking it against the live feed first (a card that
     * changed since the list was read is skipped) and recording each attempted instance so a
     * refusal, highlight move, or slow clear never retries every 15 s. Only while the app is in front.
     */
    internal fun checkTimedDefaults() {
        if (!timedDefaultEnabled || !foreground) return
        val entries = questionsFeed.entries
        if (entries.isEmpty() && !questionsFeed.visible) return
        val liveIds = entries.map { it.key to it.generation }.toSet() + questionsFeed.aggregator.liveQuestionIds()
        if (timedDefaultVetoed.any { it !in liveIds }) timedDefaultVetoed = timedDefaultVetoed.intersect(liveIds)
        if (timedDefaultAttempted.any { it !in liveIds }) timedDefaultAttempted = timedDefaultAttempted.intersect(liveIds)
        val due = com.billmongan.herdrdroid.questions.dueDefaults(
            entries, System.currentTimeMillis(),
            timedDefaultMinutes, timedDefaultEnabled, timedDefaultSuppressedKeys(entries))
        var poked = false
        for (e in due) {
            val prompt = e.prompt ?: continue
            // Shared picker: the highlight is trusted; the notification's button is app-owned only (L5).
            val choice = com.billmongan.herdrdroid.questions.recommendedChoice(prompt) ?: continue
            val target = e.target as? CardTarget ?: continue
            if (answerInFlight(e.source.serverId, e.source.pane.id)) continue
            val current = questionsFeed.aggregator.entry(e.key) ?: continue
            if (current.generation != e.generation || current.prompt != prompt || current.state != e.state) continue
            timedDefaultAttempted = timedDefaultAttempted + (e.key to e.generation)
            poked = true
            answerChoice(e.source.pane.id, prompt, choice, target = target,
                feedback = { s -> questionsFeed.note(e.key, questionsRefusal(target, s)) })
        }
        if (poked) questionsFeed.poke()
    }

    var alertUsage by mutableStateOf(prefs.alertUsage)
        private set

    fun changeAlertUsage(on: Boolean) {
        alertUsage = on
        prefs.alertUsage = on
    }

    /** Every agent with readings on the open server: its latest reading and its history. */
    fun usageOverview(): List<Triple<String, QuotaReading, List<QuotaPoint>>> =
        buildUsageOverview(current?.id, quotas.current(System.currentTimeMillis()), prefs.quotaHistory)

    // -- Shared from other apps ----------------------------------------------------------------------

    /** Something shared into HerdrDroid, waiting for an agent to be picked. */
    data class Share(val text: String?, val uri: Uri?)

    var pendingShare by mutableStateOf<Share?>(null)
        private set

    /** 2.2.20 (hd2220-bench-filing): a bench failure draft waiting for the Board editor. */
    var benchDraft by mutableStateOf<BenchDraft?>(null)
        private set
    /** Failed rows parsed from a shared bench report, waiting for the user to pick one. */
    var benchShare by mutableStateOf<List<BenchFailure>?>(null)
        private set
    /** A note about a bench filing, such as a duplicate found on the cached board. */
    var benchNotice by mutableStateOf<String?>(null)
        private set
    /** A cached card found by a bench filing, opened once on the Board. */
    var benchExisting by mutableStateOf<Pair<String, String>?>(null)
        private set

    /**
     * 2.2.20 (hd2220-bench-filing): file one failed local bench case as a Board card draft. The
     * user still reviews and taps Save in the existing editor; a duplicate on the selected server
     * is not filed again.
     */
    fun fileBenchCheck(server: String, check: BenchCheck, seconds: Long, evidence: String) {
        fileBenchFailure(server, BenchFailure(
            source = "HerdrDroid", id = check.id, section = "HerdrDroid", screen = check.screen,
            timeSeconds = seconds, evidence = safeBenchEvidence(evidence),
            version = BuildConfig.VERSION_NAME, build = if (BuildConfig.DEBUG) "local-safe" else "release",
        ))
    }

    fun fileBenchFailure(server: String, failure: BenchFailure) {
        when (val match = findBenchCard(boardStore.state.value, server, failure.source, failure.id)) {
            is BenchMatch.Card -> {
                benchDraft = null
                benchNotice = "Already on the board: ${match.card.title}"
                benchExisting = server to match.card.id
                screen = Screen.Board
            }
            is BenchMatch.Queued -> {
                benchDraft = null
                benchNotice = "Already queued: ${match.title}"
                benchExisting = null
                screen = Screen.Board
            }
            null -> {
                benchDraft = BenchDraft(server, benchCardDraft(failure))
                benchNotice = null
                benchExisting = null
                screen = Screen.Board
            }
        }
    }

    fun fileSharedBenchFailure(server: String, failure: BenchFailure) {
        benchShare = null
        fileBenchFailure(server, failure)
    }

    fun dismissBenchShare() { benchShare = null }

    fun clearBenchDraft() { benchDraft = null; benchNotice = null; benchExisting = null }

    fun receiveShare(text: String?, uri: Uri?) {
        if (text.isNullOrBlank() && uri == null) return
        // A shared bench report with failed rows is offered as Board cards, never dropped into a
        // composer as raw text. Anything else keeps the ordinary share path.
        if (uri == null) {
            val failures = parseBenchFailures(text.orEmpty())
            if (failures.isNotEmpty()) {
                benchShare = failures
                benchDraft = null
                benchNotice = null
                benchExisting = null
                pendingShare = null
                screen = Screen.Board
                return
            }
        }
        pendingShare = Share(text?.trim(), uri)
        benchShare = null
        if (herdr != null && screen !is Screen.Tabs) screen = Screen.Tabs
    }

    fun discardShare() { pendingShare = null }

    /** Puts the shared text (and a shared file, uploaded first) into [pane]'s message box. */
    fun sendShareTo(pane: Pane) {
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
        attach(s.uri) { path ->
            prefills[prefillKey(serverId, pane.id)] = if (text.isNotBlank()) "$text\n\n$path " else com.billmongan.herdrdroid.herdr.withAttachment("", path)
            openPane(pane.id)
        }
    }

    /** Where Settings was scrolled to, kept across the rebuild a theme change causes. */
    var settingsScroll = 0

    // -- Snippets ----------------------------------------------------------------------------------

    var snippets by mutableStateOf(loadSnippets())
        private set

    private fun loadSnippets(): List<com.billmongan.herdrdroid.ui.Snippet> = runCatching {
        val a = org.json.JSONArray(prefs.snippets)
        (0 until a.length()).map { a.getJSONObject(it).let { o -> com.billmongan.herdrdroid.ui.Snippet(o.getString("name"), o.getString("text")) } }
    }.getOrDefault(emptyList())

    private fun saveSnippets(list: List<com.billmongan.herdrdroid.ui.Snippet>) {
        snippets = list
        prefs.snippets = org.json.JSONArray(list.map { org.json.JSONObject().put("name", it.name).put("text", it.text) }).toString()
    }

    fun addSnippet(s: com.billmongan.herdrdroid.ui.Snippet) = saveSnippets(snippets.filterNot { it.name == s.name } + s)
    fun removeSnippet(s: com.billmongan.herdrdroid.ui.Snippet) = saveSnippets(snippets - s)

    fun chooseDarkPalette(p: DarkPalette) {
        darkPalette = p
        prefs.darkPalette = p.name
    }

    fun changeWatching(on: Boolean) {
        watching = on
        prefs.watching = on
        if (on) startWatching() else {
            watchJob?.cancel()
            WatchService.stop(getApplication())
        }
        alertHermesPrompts()
    }

    fun changeWatchOthers(on: Boolean) {
        watchOthers = on
        prefs.watchOthers = on
        startWatching()
    }

    fun changeAlertDone(on: Boolean) {
        alertDone = on
        prefs.alertDone = on
    }

    /** The other servers that can be watched without asking for anything. */
    private fun watchable(): List<Server> = servers.filter {
        it.id != current?.id && it.fingerprint != null && canSignInSilently(it) && true &&
            // A WebSocket server is watched only while the app is in front, so it can sleep otherwise.
            (!it.overWebSocket || foreground)
    }

    /** Starts the other-server watcher and, with alerts on, the background loop and service. */
    /**
     * The watcher for every other server, which fills the drawer. It runs whether or not a server
     * is open: every 5 seconds while alerts are on, 10 otherwise.
     */
    private fun ensureFleet() {
        if (!watchOthers) { fleet?.stop(); fleet = null; return }
        val f = fleet ?: Fleet(
            viewModelScope,
            credentials = { s -> credentialsFor(s, savedPassword(s)) },
            keystoreKey = SshKeyVault::provider,
            onSeen = { st ->
                noteLastActivity(st.server.id, st.panes, emptyMap(), complete = st.complete)
                trackDone(st.server.id, st.panes)
                discoverBoard(st.server.id)
                noticeChanges(st.server.id, st.server.label, st.panes, complete = st.complete) { clientFor(st.server.id) }
            },
            // 1.2.8: watched servers get the same work sweep as the open one, so an agent with a
            // running shell there shows as working in the drawer, cards and notifications.
            busyOf = { h -> h.workCounts(h.panes0Cache, transcriptScript).second },
            sessionMss = ::sessionMssFor,
            learnedMss = ::learnedMssFor,
        ).also { fleet = it }
        f.everyMs = NeedsYouCadence.fleetGapMs(watching, drawerShown, foreground)
        f.screenOn = ::screenOn
        f.watch(watchable())
    }

    /** The other servers' read gap for the drawer and the app's place (2.1.4). */
    private fun tuneFleet() {
        fleet?.everyMs = NeedsYouCadence.fleetGapMs(watching, drawerShown || questionsFeed.visible, foreground)
    }

    private var pushJob: Job? = null
    private val statusPush = com.billmongan.herdrdroid.herdr.StatusPush { android.os.SystemClock.elapsedRealtime() }
    private val backgroundPush = com.billmongan.herdrdroid.herdr.StatusPush { android.os.SystemClock.elapsedRealtime() }
    internal var staleClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    private val staleStatus = com.billmongan.herdrdroid.herdr.StaleStatus { staleClock() }

    /**
     * 2.1.4 (Bill: "maybe you can pull in the background a little more often or something like that
     * or even do a push thing"): while the app is in front, one herdr wait on the open server ends
     * when any agent's state changes or a Claude or OpenCode screen shows a dialog, and the list is
     * read at once. The screens' own list polls stay as the safety net. One loop per app, idle
     * (no command) while the app is behind, locked, offline or on herdr-core.
     */
    private fun ensureStatusPush() {
        if (pushJob?.isActive == true) return
        pushJob = viewModelScope.launch {
            while (isActive) {
                val h = herdr
                val list = panes
                if (h == null || !foreground || locked || link != Link.CONNECTED || h.backend == Backend.CORE || list.none { it.agent != null }) {
                    delay(1_000); continue
                }
                val r = try {
                    statusPush.round(h, list, NeedsYouCadence.PUSH_WAIT_MS) {
                        if (foreground && herdr === h) { refreshPanes(); panes } else null
                    }
                } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
                delay(if (r == null) NeedsYouCadence.WAIT_RETRY_MS else NeedsYouCadence.pauseAfter(r.wake != null, r.elapsedMs, NeedsYouCadence.PUSH_WAIT_MS))
            }
        }
    }

    private fun startWatching() {
        if (herdr == null) return
        ensureStatusPush()
        ensureFleet()
        if (!watching) return
        Notify.channels(getApplication())
        WatchService.start(getApplication(), "Watching ${current?.label ?: "your server"}" + if (watchOthers && watchable().isNotEmpty()) " and ${watchable().size} more" else "")
        if (watchJob?.isActive == true) return
        watchJob = viewModelScope.launch {
            while (isActive) {
                // In front, the screens refresh panes themselves; behind, this keeps alerts coming.
                val h = herdr
                if (foreground || h == null || current?.overWebSocket == true) { delay(3_000); continue }
                // Behind (1.4.1): wait on herdr for any agent to change state, up to 60 s, instead of
                // asking every few seconds; where herdr can't wait, poll every 3 s (12 s, screen off).
                // 2.1.4: the wait also watches the Claude and OpenCode screens herdr doesn't report on,
                // and a wake reads the list at once, no more than once every 2 s.
                val r = runCatching {
                    backgroundPush.round(h, panes, NeedsYouCadence.BACKGROUND_WAIT_MS) {
                        if (!foreground && herdr === h) { runCatching { refreshPanes() }; panes } else null
                    }
                }.getOrNull()
                if (r?.wake == null) {
                    delay(if (screenOn()) 3_000 else 12_000)
                    if (!foreground && herdr === h) runCatching { refreshPanes() }
                } else delay(NeedsYouCadence.pauseAfter(true, r.elapsedMs, NeedsYouCadence.BACKGROUND_WAIT_MS))
            }
        }
    }

    /** The user is looking at [paneId] of [serverId] now, in the chat or the terminal view. */
    private fun paneOnScreen(serverId: String, paneId: String): Boolean =
        foreground && !locked && serverId == current?.id && serverId == screenServer && (screen as? Screen.Agent)?.paneId == paneId

    /** The pane on screen. [hermesAsks]: its Hermes chat shows a prompt, which herdr's status doesn't tell. */
    private data class ShownPane(val key: Pair<String, String>, val hermesAsks: Boolean)

    private fun shownPane(): ShownPane? {
        val server = current?.id ?: return null
        val pane = (screen as? Screen.Agent)?.paneId?.takeIf { paneOnScreen(server, it) } ?: return null
        return ShownPane(server to pane, hermesPaneId() == pane && hermesPromptCards.any { it.native != null })
    }

    /** The pane on screen as last read, kept for the moment it leaves the screen (a server switch empties [panes]). */
    private var lastOnScreen: Pair<Pair<String, String>, Pane>? = null

    /** "server|pane" keys that left the screen: the next look at one that waits announces it, change or no change. */
    private val leftPanes = HashSet<Pair<String, String>>()

    /**
     * "server|pane" keys whose look after leaving found nothing asked, with the time (elapsedRealtime) of the next
     * look: the agent may have been drawing, or herdr may keep the old wait until the agent asks again.
     */
    private val lookAgain = HashMap<Pair<String, String>, Long>()
    private val SECOND_LOOK_MS = 5_000L
    private val LOOK_AGAIN_MS = 30_000L
    /** The pauses before each further read of a dialog the app can't read: quick ones until it stands still, then slow ones in case it can be read after all. */
    private val UNREAD_LOOKS_MS = longArrayOf(700L, 700L, 1_500L, 3_000L, 10_000L, LOOK_AGAIN_MS)
    /** After [UNREAD_SLOW_AFTER_MS] such a dialog is read only this often: it may stay open all night. */
    private val UNREAD_SLOW_LOOK_MS = 60_000L
    private val UNREAD_SLOW_AFTER_MS = 5 * 60_000L
    /** The pause after a read that no longer showed the dialog, before a second one settles that it went. */
    private val GONE_LOOK_MS = 1_500L

    /** "server|pane" keys whose current wait was seen to be an error, or to ask nothing. */
    private val notAsking = HashSet<Pair<String, String>>()

    /** When (elapsedRealtime) the last screen read of a pane that was left showed a question. */
    private val askedAt = HashMap<Pair<String, String>, Long>()

    /** When the pane on screen last changed state there; a screen read before that doesn't show what it waits on. */
    private var shownStateAt = 0L

    /** The last screen read of the pane [key] while it was shown, in either view, with its time. */
    private fun lastScreenOf(key: Pair<String, String>): Pair<String, Long>? = listOfNotNull(
        (paneText to paneTextAt).takeIf { paneTextPane == key.second && it.first.isNotBlank() },
        paintedTerminal?.takeIf { it.source.server == key.first && it.source.pane.id == key.second && it.text.isNotBlank() }?.let { it.text to it.capturedAt },
    ).maxByOrNull { it.second }

    /**
     * 2.2.20 (Bill: "don't say xxx is waiting for your question when I'm in that agents terminal view"): the pane
     * on screen has no alert beside it, and one left with its question still open is announced then. Everything
     * that puts a pane on screen or takes it off (navigation, the app's place, the lock, the open server) is
     * state, so this one watcher sees every way in and out. The Questions view shows the question too, so a pane
     * left for it counts as left once that view is.
     */
    private suspend fun watchShownPane() {
        var shown: ShownPane? = null
        var inQuestions = false
        androidx.compose.runtime.snapshotFlow {
            shownPane() to (foreground && !locked && screen == Screen.Questions)
        }.collect { (now, questions) ->
            val fromQuestions = inQuestions
            inQuestions = questions
            if (questions) return@collect
            val left = shown
            shown = now
            if (left?.key == now?.key && !fromQuestions) return@collect
            guardAlertJob("screen alerts") {
                left?.takeIf { it.key != now?.key }?.let(::announceLeft)
                now?.key?.let { key ->
                    leftPanes -= key
                    lookAgain -= key
                    alertJobs.remove(key)?.cancel()
                    Notify.withdrawWaiting(getApplication(), key.first, key.second)
                    lastOnScreen = panes.firstOrNull { it.id == key.second }?.let { key to it }
                    shownStateAt = 0L
                }
            }
            alertHermesPrompts()
        }
    }

    private fun announceLeft(left: ShownPane) {
        val key = left.key
        leftPanes += key
        val server = servers.firstOrNull { it.id == key.first } ?: return
        var pane = lastOnScreen?.takeIf { it.first == key }?.second ?: return
        // With no live link the alert comes at once, without the question, rather than wait for a reconnect.
        // A WebSocket server is never read in the background: that would open its connection again.
        fun live() = herdr?.takeIf { current?.id == server.id && link == Link.CONNECTED && (foreground || !server.overWebSocket) }
        // A read from before the pane's last change of state doesn't show what it waits on.
        val (text, readAt) = lastScreenOf(key)?.takeIf { it.second >= shownStateAt } ?: ("" to 0L)
        val waiting = pane.status == Status.NEEDS_YOU
        val asks = text.isNotBlank() && (detectPrompt(text, blocked = waiting, agent = pane.agent) != null ||
            waiting && (com.billmongan.herdrdroid.herdr.showsQuestionDialog(text) ||
                com.billmongan.herdrdroid.herdr.unreadDialog(text, pane.agent)))
        if (asks) askedAt[key] = android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - readAt) else askedAt -= key
        if (waiting) {
            // Only what shows that nothing is asked counts: a dialog the app can't read is no prompt either.
            if (!asks && (pane.openCodeStaleBlock || text.isNotBlank() &&
                    (com.billmongan.herdrdroid.herdr.agentErrorNotice(text, pane.agent, pane.agentName) != null ||
                        com.billmongan.herdrdroid.herdr.composerFooterSaysWorking(text, pane.agent) ||
                        staleNeedsYouScreen(pane.agent, text, pane.id)))) notAsking += key
            else if (text.isNotBlank()) notAsking -= key
        } else if (live() == null && asks) {
            // The question was on screen before the pane list said so, and nothing will read that list now.
            pane = pane.copy(status = Status.NEEDS_YOU)
        } else if (watching && left.hermesAsks && (hermesPromptCards.isEmpty() || current?.id != server.id)) {
            // Hermes's own alert went with the connection.
            Notify.unread(getApplication(), server.id, server.label, pane.id, pane.agentName)
        }
        // Once another server is open, the link that watches this one, if it is up, reads on.
        noticeChanges(server.id, server.label, listOf(pane)) {
            live() ?: clientFor(server.id)?.takeIf {
                current?.id != server.id && it.connectionIdentity != null && (foreground || !server.overWebSocket)
            }
        }
    }

    /** Each pane's running alert confirmation (2.2.2), "server|pane" to job: one at a time per pane. */
    private val alertJobs = HashMap<Pair<String, String>, Job>()

    private suspend fun readCodexAlertViewport(h: Herdr, pane: Pane, connection: Any): String? {
        if (h.backend != Backend.TUI || pane.scrollOffset?.let { it != 0 } == true) return null
        return try {
            if (h.cardPane(pane.id, connection)?.sameCardOccupant(pane) != true) return null
            h.readCardViewport(pane.id, connection, timeoutSeconds = 3).takeUnless { it.isBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun codexAlertIsQueued(text: String): Boolean =
        com.billmongan.herdrdroid.herdr.codexFollowUpRows(text).isNotEmpty() &&
            detectPrompt(text, blocked = true, agent = "codex") == null

    /** How long an agent gets to redraw after an answer before its screen is read for an alert. */
    private val ANSWER_REDRAW_MS = 1_500L

    /**
     * Compares each pane's status with the last one seen and raises an alert when an agent starts
     * waiting on you. The pane on screen is skipped until it leaves the screen ([watchShownPane]).
     */
    internal fun noticeChanges(
        serverId: String, serverLabel: String, seen: List<Pane>, complete: Boolean = false, client: () -> Herdr?,
    ) {
        cardCache.listed(serverId, seen, complete)
        val app = getApplication<Application>()
        if (complete) {
            val live = seen.mapTo(hashSetOf()) { it.id }
            fun closed(key: Pair<String, String>) = key.first == serverId && key.second !in live
            leftPanes.removeAll(::closed)
            lookAgain.keys.removeAll(::closed)
            askedAt.keys.removeAll(::closed)
            notAsking.removeAll(::closed)
            if (lastOnScreen?.first?.let(::closed) == true) lastOnScreen = null
            val tracked = (lastStatus.keys + alertJobs.keys + alertOrigins.keys + summaryOrigins.keys + terminalDismissals.keys)
            for (key in tracked) {
                if (key.first != serverId || key.second in live) continue
                lastStatus.remove(key)
                alertJobs.remove(key)?.cancel()
                alertOrigins.remove(key)
                summaryOrigins.remove(key)
                terminalDismissals.remove(key)
                Notify.clear(app, serverId, key.second)
            }
        }
        seen.forEach { reconcileTerminalDismissal(serverId, serverLabel, it, client) }
        if (!watching) {
            alertOrigins.keys.removeAll { it.first == serverId }
            leftPanes.removeAll { it.first == serverId }
            lookAgain.keys.removeAll { it.first == serverId }
            seen.forEach { lastStatus[serverId to it.id] = terminalAnswerStatus(it, serverId) ?: it.status }
            return
        }
        for (raw in seen) {
            val p = terminalAnswerStatus(raw, serverId)?.let { raw.copy(status = it) } ?: raw
            val key = serverId to p.id
            val before = lastStatus[key]
            lastStatus[key] = p.status
            val onScreen = paneOnScreen(serverId, p.id)
            if (before != null && before != p.status) {
                notAsking -= key
                lookAgain -= key
                if (onScreen) shownStateAt = System.currentTimeMillis()
            }
            if (onScreen || lastOnScreen?.first == key) lastOnScreen = key to p
            val firstLook = leftPanes.remove(key)
            val due = lookAgain[key]?.let { android.os.SystemClock.elapsedRealtime() >= it } == true
            val left = (due || firstLook) && !onScreen && p.status == Status.NEEDS_YOU
            if (left) lookAgain -= key
            if (p.isProbe) {
                alertOrigins.remove(serverId to p.id)
                summaryOrigins.remove(serverId to p.id)
                alertJobs.remove(key)?.cancel()
                if (Notify.isShowing(app, serverId, p.id)) Notify.clear(app, serverId, p.id)
                continue
            }
            val codexWaiting = p.agent.equals("codex", true) && p.status == Status.NEEDS_YOU
            if (!left && before == p.status && codexWaiting &&
                alertJobs[key]?.isActive != true && Notify.isShowing(app, serverId, p.id)) {
                alertJobs[key] = viewModelScope.launch {
                    val h = client() ?: return@launch
                    val connection = h.connectionIdentity ?: return@launch
                    val live = readCodexAlertViewport(h, p, connection) ?: return@launch
                    if (!isActive || !watching || lastStatus[key] != Status.NEEDS_YOU ||
                        h !== client() || h.connectionIdentity !== connection || probePane(serverId, p.id)) return@launch
                    if (codexAlertIsQueued(live)) {
                        alertOrigins.remove(serverId to p.id)
                        summaryOrigins.remove(serverId to p.id)
                        Notify.clear(app, serverId, p.id)
                    }
                }
                continue
            }
            if (!left && (before == null || before == p.status) || p.agent == null) continue
            // A new state ends both the old read and its authority to answer. A pane left is in the same state.
            if (!left) {
                alertOrigins.remove(serverId to p.id)
                summaryOrigins.remove(serverId to p.id)
            }
            alertJobs.remove(key)?.cancel()
            if (onScreen) continue
            when {
                p.status == Status.NEEDS_YOU -> alertJobs.put(key, viewModelScope.launch {
                    if (left) {
                        // An answer on its way, or just gone in, may already have settled the question. Keys from
                        // the terminal have no flag of their own, but hold the pane's lane until they went.
                        androidx.compose.runtime.snapshotFlow { answerInFlight(serverId, p.id) }.first { !it }
                        kotlinx.coroutines.withTimeoutOrNull(ANSWER_HOLD_MS) { paneDispatch.run(key) { } }
                        if (justAnswered(key)) delay(ANSWER_REDRAW_MS)
                    }
                    // Glyphs kept (2.1.2), as the tap's read keeps them, so the question identity the
                    // alert carries is computed from the same text the tap compares it with.
                    val alertClient = client()
                    val alertConnection = alertClient?.connectionIdentity
                    val live = if (codexWaiting && alertClient != null && alertConnection != null)
                        readCodexAlertViewport(alertClient, p, alertConnection) else null
                    if (!isActive || probePane(serverId, p.id)) return@launch
                    if (live != null && (alertClient !== client() || alertClient?.connectionIdentity !== alertConnection)) return@launch
                    if (live != null && codexAlertIsQueued(live)) {
                        Notify.clear(app, serverId, p.id)
                        return@launch
                    }
                    var text = live ?: runCatching { alertClient?.read(p.id, NOTIFY_READ_LINES, preserveGlyphs = true) }.getOrNull().orEmpty()
                    if (!isActive || probePane(serverId, p.id)) return@launch
                    // A screen that couldn't be read: one plain notice, no question and no Reply (1.4.2, from review).
                    // Silent where most likely nothing is asked: an error, a stale status, a question just answered (2.2.20).
                    if (text.isBlank()) {
                        // The look before this one read the screen, and nothing was asked.
                        if (left && !firstLook) {
                            lookAgain[key] = android.os.SystemClock.elapsedRealtime() + LOOK_AGAIN_MS
                            return@launch
                        }
                        // A question seen once the agent had time to redraw is the next one, not the one answered.
                        val settled = answeredAt(key)?.let { it + ANSWER_REDRAW_MS > (askedAt[key] ?: 0L) } == true
                        Notify.unread(app, serverId, serverLabel, p.id, p.agentName, quiet = left && (key in notAsking || settled))
                        return@launch
                    }
                    fun cardOn(screen: String) = HermesTelegramPrompt.forPane(detectPrompt(screen, blocked = true, agent = p.agent), p)?.let { if (it.historyReviewOnly) it.forCard() else it }
                    var prompt = cardOn(text)
                    /** The wait this job began for goes on, and nobody is looking at it. */
                    fun waitsUnseen() = watching && !probePane(serverId, p.id) && lastStatus[key] == Status.NEEDS_YOU && !paneOnScreen(serverId, p.id)
                    // The link the last screen came over: a reconnect replaces it, and the alert's answers belong to it.
                    var source = alertClient
                    var sourceConnection = alertConnection
                    /** The screen again over the link open now; blank when there is none (a read would open one) or it can't be read. */
                    suspend fun nextRead(): String {
                        val h = client() ?: return ""
                        val connection = h.connectionIdentity ?: return ""
                        val screen = if (codexWaiting) readCodexAlertViewport(h, p, connection).orEmpty()
                            else runCatching { h.read(p.id, NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }.getOrNull().orEmpty()
                        if (screen.isBlank() || h !== client() || h.connectionIdentity !== connection) return ""
                        source = h
                        sourceConnection = connection
                        return screen
                    }
                    // 2.2.20: nothing asks on this read, but herdr says the agent waits. The dialog may be half drawn, so it is
                    // read once more. A pane that was left has its own second look below.
                    if (prompt == null && !left && !com.billmongan.herdrdroid.herdr.unreadDialog(text, p.agent) &&
                        com.billmongan.herdrdroid.herdr.agentErrorNotice(text, p.agent, p.agentName) == null) {
                        delay(SECOND_LOOK_MS)
                        if (!waitsUnseen()) return@launch
                        val next = nextRead()
                        if (!isActive || !waitsUnseen()) return@launch
                        if (codexWaiting && codexAlertIsQueued(next)) {
                            Notify.clear(app, serverId, p.id)
                            return@launch
                        }
                        if (next.isNotBlank()) {
                            text = next
                            prompt = cardOn(next)
                        } else lookAgain[key] = android.os.SystemClock.elapsedRealtime() + LOOK_AGAIN_MS
                    }
                    // An agent's error, not a question (1.4.2): its own alert, once per change of state.
                    // 2.2.0: OpenCode's failed turn too, read whole; one already acknowledged raises nothing.
                    val notice = if (prompt == null) com.billmongan.herdrdroid.herdr.agentErrorNotice(text, p.agent, p.agentName) else null
                    if (notice != null) {
                        notAsking += key
                        // Left on screen, it was seen there.
                        if (!left && !errorAcknowledged(serverId, p, notice)) Notify.agentError(app, serverId, serverLabel, p.id, p.agentName, notice.summary)
                        return@launch
                    }
                    // 2.2.20: a dialog in a shape the app can't read as a card is still a question. One alert says so once
                    // two reads agree; a later read that does give a card replaces it without a sound.
                    var unreadShown = false
                    if (prompt == null && com.billmongan.herdrdroid.herdr.unreadDialog(text, p.agent)) {
                        val reads = com.billmongan.herdrdroid.herdr.UnreadReads().also { it.onRead(text, p.agent, null) }
                        val pauses = ArrayDeque(UNREAD_LOOKS_MS.toList())
                        val slowAt = android.os.SystemClock.elapsedRealtime() + UNREAD_SLOW_AFTER_MS
                        var gone = 0
                        fun tell() {
                            notAsking -= key
                            Notify.unread(app, serverId, serverLabel, p.id, p.agentName, dialog = true)
                            unreadShown = true
                        }
                        while (true) {
                            if (pauses.isEmpty() && !unreadShown) {
                                // No two reads agreed (the link dropped, or a row over the dialog keeps moving), but the
                                // last one that came back has it open: a question missed is worse than one half read.
                                if (gone > 0) break
                                tell()
                            }
                            delay(pauses.removeFirstOrNull()
                                ?: if (android.os.SystemClock.elapsedRealtime() < slowAt) LOOK_AGAIN_MS else UNREAD_SLOW_LOOK_MS)
                            if (!waitsUnseen() || unreadShown && !Notify.isShowing(app, serverId, p.id)) return@launch
                            val next = nextRead()
                            if (!isActive || !waitsUnseen() || unreadShown && !Notify.isShowing(app, serverId, p.id)) return@launch
                            if (next.isBlank()) continue
                            text = next
                            prompt = cardOn(next)
                            val failed = reads.onRead(next, p.agent, prompt)
                            if (prompt != null) break
                            if (!com.billmongan.herdrdroid.herdr.unreadDialog(next, p.agent)) {
                                // One read without it can be a redraw; the next one, soon, says whether it went.
                                if (++gone < 2) { pauses.addFirst(GONE_LOOK_MS); continue }
                                if (unreadShown) Notify.clear(app, serverId, p.id)
                                unreadShown = false
                                break
                            }
                            gone = 0
                            if (failed && !unreadShown) tell()
                        }
                        if (prompt == null) {
                            lookAgain[key] = android.os.SystemClock.elapsedRealtime() + LOOK_AGAIN_MS
                            return@launch
                        }
                    }
                    // "Blocked" with nothing on screen that asks is a stale status, not a question (1.4.2):
                    // no alert. A screen that couldn't be read still alerts, saying so.
                    if (prompt == null && text.isNotBlank()) {
                        if (!left || firstLook) com.billmongan.herdrdroid.diag.DiagLog.log("watch", "${p.id}: herdr says blocked, but nothing on screen asks; no alert")
                        if (left) {
                            lookAgain[key] = android.os.SystemClock.elapsedRealtime() + if (firstLook) SECOND_LOOK_MS else LOOK_AGAIN_MS
                            // The list may not be read again for a minute in the background; later looks wait for it.
                            if (firstLook) {
                                delay(SECOND_LOOK_MS)
                                if (lastStatus[key] != Status.NEEDS_YOU) return@launch
                                lookAgain[key] = 0L
                                noticeChanges(serverId, serverLabel, listOf(p), client = client)
                            }
                        }
                        return@launch
                    }
                    notAsking -= key
                    // 2.2.2: a question read before its dialog finished drawing could carry chat text. The
                    // alert comes at once, saying only that a question is asked, and is updated in place
                    // (no second sound) once two reads in a row give the same complete dialog.
                    var card = prompt
                    // Past the fingerprint window the alert carries no question at all: nothing to confirm.
                    val neutralFirst = prompt != null && com.billmongan.herdrdroid.herdr.needsConfirmation(prompt) &&
                        !com.billmongan.herdrdroid.store.Vaults.locked()
                    if (prompt != null && neutralFirst) {
                        val neutral = checkNotNull(com.billmongan.herdrdroid.herdr.alertCard(prompt, confirmed = false, agent = p.agentName))
                        Notify.needsYou(app, serverId, serverLabel, p.id, p.agentName, neutral.question, emptyList(), p.agent,
                            terminalReview = true, reply = false, prompt = neutral, quietUpdate = unreadShown)
                        // Still the alert to update: watched, waiting, not open on screen, and the neutral alert not tapped or dismissed.
                        fun stillWanted() = watching && !probePane(serverId, p.id) && lastStatus[key] == Status.NEEDS_YOU && Notify.isShowing(app, serverId, p.id) &&
                            !paneOnScreen(serverId, p.id)
                        val got = com.billmongan.herdrdroid.herdr.confirmByReads(text, prompt, p.agent, null) {
                            delay(com.billmongan.herdrdroid.herdr.ALERT_CONFIRM_PAUSE_MS)
                            if (!stillWanted()) null
                            // A failed read is skipped, not the end: the next one may confirm.
                            else nextRead().also {
                                if (codexWaiting && stillWanted() && codexAlertIsQueued(it)) Notify.clear(app, serverId, p.id)
                            }
                        }
                        if (got == null || !stillWanted()) {
                            com.billmongan.herdrdroid.diag.DiagLog.log("watch", "${p.id}: question not confirmed, or the alert was opened or dismissed; the alert stays as it is")
                            return@launch
                        }
                        card = got.first
                        text = got.second
                    }
                    val asked = card
                    val askedText = text
                    withContext(Dispatchers.Main) { if (asked != null && asked.choices.isNotEmpty()) {
                        observeQuestion(serverId, p.id, asked, p.status, p.agentName, askedText)
                        rememberCard(serverId, p, asked.forCard(), askedText)
                    } }
                    if (!isActive || probePane(serverId, p.id)) return@launch
                    // 2.1.2: the alert offers the card's own options (Hermes's clarify and OpenCode's
                    // question included), answered through the same checks when tapped.
                    val origin = source?.let { registerAlertOrigin(serverId, p, it, sourceConnection) }
                    Notify.needsYou(app, serverId, serverLabel, p.id, p.agentName, asked?.question ?: "Waiting for you.", asked?.choices.orEmpty(), p.agent,
                        terminalReview = asked?.terminalReview == true || origin == null,
                        reply = com.billmongan.herdrdroid.notify.notificationOffersReply(asked), prompt = asked,
                        quietUpdate = neutralFirst || unreadShown, origin = origin.orEmpty())
                })
                // Only agents that need you notify (Bill, 2026-11-13); finishing doesn't.
                before == Status.NEEDS_YOU -> {
                    Notify.clear(app, serverId, p.id)
                    // The question was answered (or dropped) away from this screen: settle its record.
                    viewModelScope.launch(Dispatchers.Main) {
                        val log = loadedQuestions(serverId, p.id) ?: return@launch
                        val next = com.billmongan.herdrdroid.transcript.QuestionLog.gone(log, p.status == Status.WORKING, System.currentTimeMillis())
                        if (next != log) putQuestions(serverId, p.id, next)
                    }
                }
            }
        }
    }

    init {
        viewModelScope.launch { AppBus.actions.collect { a -> answerFromNotification(a) } }
        viewModelScope.launch { watchShownPane() }
        if (!locked) startBackgroundChecks()
    }

    internal class AlertOrigin(val token: String, val pane: Pane, val client: Herdr, val connection: Any,
                              val summary: QuestionEntry? = null) {
        var used = false
        var answeredAt: Long? = null
    }
    private val alertOrigins = LinkedHashMap<Pair<String, String>, AlertOrigin>()
    /** Separate verified origins for waiting-summary actions so watch-off polls do not drop live summary bindings. */
    private val summaryOrigins = LinkedHashMap<Pair<String, String>, AlertOrigin>()

    /** A notification can answer only on the session and connection that supplied its question. */
    internal fun registerAlertOrigin(server: String, pane: Pane, client: Herdr, connection: Any?): String? {
        if (connection == null || !hasStableOccupant(pane) || client.backend != Backend.TUI ||
            !alertSourceCurrent(client, server, connection)) return null
        val key = server to pane.id
        alertOrigins.remove(key)
        // hd2218-lows-4 L2: one live token per pane. A new alert retires the waiting summary's binding,
        // so the summary's older token is refused; the next summary refresh mints a fresh one.
        summaryOrigins.remove(key)
        while (alertOrigins.size >= 256) alertOrigins.remove(alertOrigins.keys.first())
        val origin = AlertOrigin(java.util.UUID.randomUUID().toString(), pane, client, connection)
        alertOrigins[key] = origin
        return origin.token
    }

    /** Every notification action (including waiting-summary approvals) must carry the exact registered origin token. */
    private fun originAccepted(a: NotifyAction, current: AlertOrigin): Boolean = current.token == a.origin

    private fun AlertOrigin.currentFor(a: NotifyAction): Boolean =
        (alertOrigins[a.serverId to a.paneId] === this || (summaryOrigins[a.serverId to a.paneId] === this && liveSummary())) &&
            alertSourceCurrent(client, a.serverId, connection)

    private data class AlertViewport(val pane: Pane, val raw: String, val occupant: String) {
        fun prompt() = HermesTelegramPrompt.forPane(detectPrompt(
            if (isOpenCode(pane.agent) || pane.agent.equals("muse", true)) raw
            else com.billmongan.herdrdroid.herdr.stripAnsi(raw),
            blocked = true, agent = pane.agent,
        ), pane)
        fun guard(prompt: Prompt?) = CardGuard(
            occupant, com.billmongan.herdrdroid.herdr.cardGuardScreen(raw, prompt, pane.agent),
        )
    }

    private fun alertSourceCurrent(h: Herdr, server: String, connection: Any): Boolean =
        !locked && h.connectionIdentity === connection &&
            if (server == current?.id) herdr === h && link == Link.CONNECTED else fleet?.herdr(server) === h

    /** A successful answer may advance a dialog without a Herdr status transition. */
    private fun watchAnsweredAlert(app: Application, address: NotifyAction, origin: AlertOrigin, answered: Prompt) {
        val server = address.serverId
        val paneId = address.paneId
        val key = server to paneId
        fun stillWanted() =
            watching && origin.currentFor(address) && lastStatus[key] == Status.NEEDS_YOU &&
                !probePane(server, paneId) &&
                !paneOnScreen(server, paneId) &&
                Notify.isShowing(app, server, paneId)

        if (!stillWanted()) return
        alertJobs.remove(key)?.cancel()
        alertJobs[key] = viewModelScope.launch {
            val readAddress = NotifyAction(server, paneId, "", false, "", agent = origin.pane.agent)
            val answeredIdentity = com.billmongan.herdrdroid.notify.alertIdentity(answered)
            val answeredOptions = com.billmongan.herdrdroid.notify.alertOptionsSig(answered.choices)
            // A per-answer check also works when a background watcher is sleeping in a long wait.
            for (pause in listOf(300L, 600L, 1_000L, 1_700L, 2_400L)) {
                delay(pause)
                if (!stillWanted()) return@launch
                try {
                    val first = readAlertViewport(readAddress, origin) ?: continue
                    val next = first.prompt() ?: continue
                    if (com.billmongan.herdrdroid.notify.alertIdentity(next) == answeredIdentity &&
                        com.billmongan.herdrdroid.notify.alertOptionsSig(next.choices) == answeredOptions) continue
                    delay(com.billmongan.herdrdroid.herdr.ALERT_CONFIRM_PAUSE_MS)
                    if (!stillWanted()) return@launch
                    val second = readAlertViewport(readAddress, origin) ?: continue
                    val settled = second.prompt() ?: continue
                    if (first.occupant != second.occupant || !cardAnswerStillFits(next, settled)) continue
                    if (!stillWanted()) return@launch
                    val token = registerAlertOrigin(server, second.pane, origin.client, origin.connection) ?: return@launch
                    val serverLabel = current?.takeIf { it.id == server }?.label
                        ?: servers.firstOrNull { it.id == server }?.label ?: "Server"
                    Notify.needsYou(app, server, serverLabel, paneId, second.pane.agentName, settled.question,
                        settled.choices, second.pane.agent, reply = com.billmongan.herdrdroid.notify.notificationOffersReply(settled),
                        prompt = settled, quietUpdate = true, origin = token)
                    if (settled.choices.isNotEmpty()) {
                        observeQuestion(server, paneId, settled, Status.NEEDS_YOU, second.pane.agentName, second.raw)
                        rememberCard(server, second.pane, settled.forCard(), second.raw)
                    }
                    return@launch
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // Keep the original alert on transient read failures.
                }
            }
        }
    }

    private suspend fun readAlertViewport(a: NotifyAction, origin: AlertOrigin): AlertViewport? {
        if (!origin.currentFor(a)) return null
        val (pane, occupant) = origin.client.cardPaneGuarded(a.paneId, origin.connection) ?: return null
        if (occupant == null || !origin.pane.sameCardOccupant(pane) ||
            a.agent != null && !a.agent.equals(pane.agent, true)) return null
        val raw = origin.client.readStyledViewport(a.paneId, origin.connection)
        if (!origin.currentFor(a) || com.billmongan.herdrdroid.herdr.stripAnsi(raw).isBlank()) return null
        return AlertViewport(pane, raw, occupant)
    }

    private suspend fun sendAlertInput(a: NotifyAction, origin: AlertOrigin, view: AlertViewport,
        prompt: Prompt?, input: CardInput) {
        if (!origin.currentFor(a) || probePane(a.serverId, a.paneId))
            throw CardCheckFailed()
        // Bound to precisely this viewport and occupant on the host, under the same connection.
        val lane = a.serverId to a.paneId
        val permit = writeGate.open(lane) ?: throw CardCheckFailed()
        try {
            origin.client.sendCardInput(a.paneId, input, view.guard(prompt), origin.connection, permit,
                shellOnly = a.serverId in noPython3, onShellFallback = { shellCheckFallback(a.serverId) })
        } finally {
            writeGate.finish(lane, permit)
        }
    }

    /** A notification button: answer only if the same question is still on screen. */
    private suspend fun answerFromNotification(tap: NotifyAction) {
        val app = getApplication<Application>()
        val key = tap.serverId to tap.paneId
        val summary = tap.origin.startsWith("summary:")
        if (!summary && probePane(tap.serverId, tap.paneId)) {
            Notify.clear(app, tap.serverId, tap.paneId)
            return
        }
        val origin = if (summary) summaryOrigins[key] else alertOrigins[key]
        if (origin == null || !originAccepted(tap, origin) || !origin.currentFor(tap) ||
            origin.used || (summary && probePane(tap.serverId, tap.paneId))) {
            if (summary || (origin?.currentFor(tap) != true && Notify.isShowing(app, tap.serverId, tap.paneId)))
                Notify.sending(app, tap.serverId, tap.paneId, "Open HerdrDroid to answer",
                    "The question is no longer available or its connection changed.")
            return
        }
        // Consume before any suspension. A delayed duplicate cannot outlive the normal alert cooldown.
        val a = if (summary) {
            origin.used = true
            val prompt = origin.summary?.prompt ?: return
            val choice = Notify.summaryChoice(prompt) ?: return
            NotifyAction(tap.serverId, tap.paneId, choice.keys, choice.pressEnter, prompt.question,
                label = choice.label, agent = origin.pane.agent, options = alertOptionsSig(prompt.choices),
                identity = alertIdentity(prompt), origin = origin.token)
        } else tap
        // One answer per question (1.4.2, from review): taps are handled one after another, so a second
        // tap for a question already answered from its alert is dropped for 15 seconds, before the
        // pane may have redrawn.
        val at = origin.answeredAt
        if (at != null && System.currentTimeMillis() - at < 15_000) {
            // Already answered: the alert says so rather than staying on "Sending" (1.4.2, from review).
            Notify.sending(app, a.serverId, a.paneId, "Answered", "This question was already answered.")
            return
        }
        val flight = a.serverId to a.paneId
        val release = paneDispatch.tryAcquire(flight)
        if (release == null || !beginAnswer(flight)) {
            release?.invoke()
            Notify.sending(app, a.serverId, a.paneId, "Answer in progress", "An answer is already being sent to this pane.")
            return
        }
        try {
            Notify.sending(app, a.serverId, a.paneId, "Sending your answer", if (summary) "" else a.label.ifEmpty { if (a.isReply) "Reply" else "Esc" })
            answerFromNotificationNow(a, origin, app) { origin.answeredAt = System.currentTimeMillis() }
        } finally {
            answeringCards = answeringCards - flight
            release()
        }
    }

    private suspend fun answerFromNotificationNow(a: NotifyAction, origin: AlertOrigin, app: Application, answered: () -> Unit) {
        fun stillLatest() = alertOrigins[a.serverId to a.paneId] === origin || summaryOrigins[a.serverId to a.paneId] === origin
        fun refuse(reason: String) {
            if (origin.summary != null || stillLatest()) Notify.sending(app, a.serverId, a.paneId, "Open HerdrDroid to answer", reason)
        }
        try {
            val initial = readAlertViewport(a, origin) ?: run {
                refuse("The pane's live screen could not be verified.")
                return
            }
            val now = initial.prompt()
            if (usageDialogShown(initial.pane.agent, initial.raw) || a.serverId == current?.id && usageLeftOpen(a.paneId)) {
                refuse("${initial.pane.agentName}'s usage screen is open. Close it before answering.")
                return
            }
            if (now == null || now.terminalReview || now.historyReviewOnly || now.clipped || now.guardedShortcutApproval || now.openCodeForm) {
                refuse("The active question could not be verified.")
                return
            }
            if (recentAnswerAge(a.serverId, a.paneId) {
                    if (a.isReply) cardAnswerStillFits(it, now) else notificationAnswerStillFits(it, a)
                } != null) {
                if (stillLatest()) Notify.sending(app, a.serverId, a.paneId, "Already answered", "")
                return
            }
            val label: String
            var destination = initial
            var destinationPrompt: Prompt? = now
            val input: CardInput
            if (a.isReply) {
                fun norm(value: String) = value.filterNot(Char::isWhitespace)
                val text = a.keys.trim()
                val matches = a.question.isNotBlank() && norm(now.question) == norm(a.question) &&
                    a.identity == com.billmongan.herdrdroid.notify.alertIdentity(now) &&
                    a.options == com.billmongan.herdrdroid.notify.alertOptionsSig(now.choices)
                if (!matches || !com.billmongan.herdrdroid.notify.notificationOffersReply(now) ||
                    text.isEmpty() || text.any(Char::isISOControl)) {
                    refuse("The active question or its typed reply could not be verified.")
                    return
                }
                if (a.typedRow.isNotEmpty()) {
                    val row = com.billmongan.herdrdroid.herdr.typedChatPair(now.choices, now.copilotAsk)?.first
                        ?.takeIf { it.keys == a.typedRow && norm(it.label) == norm(a.label) }
                    if (row == null || now.numberKeys && now.selected != row.keys) {
                        refuse("The typed answer row could not be verified.")
                        return
                    }
                    val move = if (now.numberKeys) emptyList() else com.billmongan.herdrdroid.herdr.moveKeys(now, row)
                    if (move == null) { refuse("The typed answer row could not be verified."); return }
                    if (move.isNotEmpty()) {
                        sendAlertInput(a, origin, initial, now, CardInput.Keys(move))
                        delay(300)
                        val reread = readAlertViewport(a, origin)
                        val live = reread?.prompt()
                        if (reread == null || reread.occupant != initial.occupant || live == null ||
                            !cardAnswerStillFits(now, live) || com.billmongan.herdrdroid.herdr.moveKeys(live, row)?.isEmpty() != true) {
                            refuse("The typed answer row could not be verified after moving.")
                            return
                        }
                        destination = reread
                        destinationPrompt = live
                    }
                } else if (now.openCodeQuestionFrame != null) {
                    val digit = now.openCodeCustom ?: run { refuse("The typed answer row could not be verified."); return }
                    sendAlertInput(a, origin, initial, now, CardInput.Keys(listOf(digit)))
                    delay(300)
                    val reread = readAlertViewport(a, origin)
                    if (reread == null || reread.occupant != initial.occupant ||
                        com.billmongan.herdrdroid.herdr.openCodeQuestionEditing(reread.raw)?.let(::norm) != norm(now.question)) {
                        refuse("OpenCode's typed answer row could not be verified.")
                        return
                    }
                    destination = reread
                    destinationPrompt = null
                } else if (now.choices.isNotEmpty()) {
                    refuse("This question has options. Open the app to choose one.")
                    return
                }
                label = text
                input = CardInput.Text(text, enter = true)
            } else {
                val choice = now.choices.firstOrNull { it.keys == a.keys }
                if (origin.summary != null && (choice == null || Notify.summaryChoice(now) != choice ||
                        now.question != a.question || choice.label != a.label || choice.pressEnter != a.pressEnter) ||
                    a.identity != com.billmongan.herdrdroid.notify.alertIdentity(now) ||
                    a.options != com.billmongan.herdrdroid.notify.alertOptionsSig(now.choices) ||
                    !notificationAnswerStillFits(now, a) ||
                    choice?.let { com.billmongan.herdrdroid.herdr.approvesFromNowOn(it) ||
                        com.billmongan.herdrdroid.herdr.blockedChoiceReason(it) != null } == true ||
                    a.keys == com.billmongan.herdrdroid.herdr.OMP_STEER ||
                    a.keys == com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT || a.keys.startsWith("grok-privacy:")) {
                    refuse("This option must be answered in the app.")
                    return
                }
                val keys = when {
                    now.openCodePermission -> com.billmongan.herdrdroid.notify.openCodePermissionAlertKeys(now, a)
                    a.isKey -> listOf("esc").takeIf { a.keys == "esc" && !now.hermesClarify }
                    choice != null -> com.billmongan.herdrdroid.herdr.menuKeys(now, choice)
                    else -> null
                }
                if (keys != null) {
                    input = CardInput.Keys(keys)
                } else if (now.hermesTelegram && choice != null && choice.pressEnter) {
                    // Final review round 2 (agy 2): one guarded submit (text and Enter in one request), Telegram pane only.
                    if (!HermesTelegramScreen.identified(destination.pane)) { refuse("The active option could not be verified."); return }
                    input = CardInput.Submit(choice.keys)
                } else if (!a.isKey && choice != null && !now.openCodePermission && now.openCodeQuestionFrame == null &&
                    !now.hermesClarify && !now.museQuota && !now.claudeAsk && now.claudeCheckboxAction == null &&
                    !now.copilotAsk && !now.grokAsk) {
                    input = CardInput.Text(choice.keys, choice.pressEnter)
                } else {
                    refuse("The active option could not be verified.")
                    return
                }
                label = choice?.label ?: "Pressed Esc"
            }
            sendAlertInput(a, origin, destination, destinationPrompt, input)
            if (!stillLatest()) return
            rememberCardAnswer(a.serverId, a.paneId, now)
            answeredElsewhere(a.serverId, a.paneId)
            answered()
            if (origin.summary != null) {
                Notify.sending(app, a.serverId, a.paneId, "Answered", "")
                refreshWaitingSummaryAndTile()
                return
            }
            Notify.sending(app, a.serverId, a.paneId, "Answered", label.take(40))
            watchAnsweredAlert(app, a, origin, now)
            runCatching { noteAnswer(a.paneId, now, label, a.serverId) }
        } catch (c: CancellationException) {
            refuse("The answer could not be confirmed.")
            throw c
        } catch (_: DeliveryUncertain) {
            answered()
            refuse("The answer may have been sent. Check the pane before answering again.")
        } catch (_: Exception) {
            refuse("The active question, pane or connection could not be verified.")
        }
    }

    /** A notification was tapped: open that pane, switching servers if it is on another one. */
    fun openFromNotification(serverId: String, paneId: String) {
        // The "isn't being watched" notice names no pane: opening the app (and unlocking it) is all it asks.
        if (paneId.isBlank()) return
        if (locked) { pendingNotification = serverId to paneId; return }
        if (serverId == current?.id) {
            openPane(paneId, "notification")
            return
        }
        val s = servers.firstOrNull { it.id == serverId } ?: return
        // A fingerprint-locked server opens only if it was already unlocked this session.
        if (!canSignInSilently(s)) {
            screen = Screen.Servers
            return
        }
        pendingOpen = paneId
        connect(s, savedPassword(s), remember = false)
    }

    /**
     * Switches to another server from the machine menu: straight away when it signs in without
     * asking, otherwise back to the server list to sign in there.
     */
    fun switchServer(s: Server) {
        if (canSignInSilently(s) && s.fingerprint != null) switchTo(s.id, null)
        else disconnect(byUser = false)
    }

    /** Switches to another watched server from the "needs you" list. */
    fun switchTo(serverId: String, paneId: String?, voice: Boolean = false) {
        if (serverId == current?.id && herdr != null) {
            if (connecting) cancelConnect()
            paneId?.let { openPane(it, "drawer") }
            return
        }
        val s = servers.firstOrNull { it.id == serverId } ?: return
        if (!canSignInSilently(s)) { cancelConnect(); screen = Screen.Servers; return }
        // If that server doesn't answer, come back to the agent you were on (its connection is
        // parked, so this is quick) rather than leaving an empty screen or the server list.
        val backServer = current
        val backPane = (screen as? Screen.Agent)?.paneId
        pendingOpen = paneId
        if (current != null) disconnectQuietly()
        connect(s, savedPassword(s), remember = false, openAgent = true, voice = voice)
        val run = connectRun
        val job = connectJob
        viewModelScope.launch {
            job?.join()
            if (run == connectRun && current == null && backServer != null && pendingHostKey == null && pendingBackendChoice == null) {
                val why = error
                pendingOpen = backPane
                connect(backServer, savedPassword(backServer), remember = false, openAgent = true)
                val fallbackRun = connectRun
                connectJob?.join()
                if (fallbackRun != connectRun) return@launch
                error = "${s.label} didn't answer" + (why?.let { ": $it" } ?: ".")
            }
        }
    }

    // -- 1.1: every agent on every server, in one drawer ------------------------------------------

    /** One agent in the drawer: the server it is on, and the status the drawer shows. */
    data class Session(val server: Server, val pane: Pane, val status: Status, val pinned: Boolean, val current: Boolean,
                       val pending: Boolean = false, val blocked: Boolean = false)

    /** Back to the agent last open on this server, or its tab list when there is none. */
    fun goHome() {
        screen = homeScreen()
    }

    private fun homeScreen(): Screen {
        val last = prefs.lastAgent.orEmpty().split("|", limit = 2)
        return if (last.getOrNull(0) == current?.id && panes.any { it.id == last.getOrNull(1) }) Screen.Agent(last[1])
            else if (current != null) Screen.Tabs else Screen.Servers
    }

    /** Whether the drawer is pulled out ([drawerOpen]). */
    /**
     * 2.1.4 (Bill: the drawer's yellow badge lit late): opening the drawer reads the open server's
     * list and pokes the other servers' watcher at once, and both are read more often while it is out.
     */
    var drawerOpen: Boolean
        get() = drawerShown
        set(v) {
            val opened = v && !drawerShown
            drawerShown = v
            tuneFleet()
            if (opened && foreground) {
                fleet?.poke()
                if (herdr != null) viewModelScope.launch { runCatching { refreshPanes() } }
            }
        }

    internal fun holdFor(serverId: String, pane: Pane) = pane.quotaHold?.takeIf {
        showQuotas && !paneBadgesBlocked(serverId) && (serverId != current?.id || link == Link.CONNECTED)
    }

    internal fun paneBadgesBlocked(serverId: String): Boolean =
        healthFor(serverId)?.health == Health.DOWN ||
            (serverId != current?.id && fleetStates[serverId]?.error != null)

    /**
     * Every agent on every server, sorted by attention; pinned ones first in
     * each group. The open server's agents are live; the others come from the watcher, or the last
     * startup check when the watcher has not reached that server yet.
     *
     * 2.2.18: [includeShells] also lists tabs with no agent (a plain shell, such as one made with
     * `herdr tab create`), but never a "probe-" tab. Only the drawer asks for them; relay, voice,
     * question and notice callers keep agents only.
     */
    /** Whether [panes] came from a complete snapshot on the current connection. */
    private var panesComplete = false

    private fun completeServerPanes(serverId: String): List<Pane>? = when {
        serverId == current?.id -> panes.takeIf { panesComplete }
        else -> fleetStates[serverId]?.takeIf { it.error == null && it.complete }?.panes
    }

    fun sessions(includeShells: Boolean = false): List<Session> {
        fun listed(p: Pane) = p.agent != null || (includeShells && !p.isProbe)
        val saved = prefs.pinnedSessions.lines().filter { it.isNotBlank() }.toSet()
        val pins = servers.fold(saved) { acc, s -> completeServerPanes(s.id)?.let { Pins.migrate(acc, s.id, it) } ?: acc }
        if (pins != saved) prefs.pinnedSessions = pins.joinToString("\n")
        val out = mutableListOf<Session>()
        val cur = current
        if (cur != null) panes.filter(::listed).forEach { p ->
            val shown = (if (link == Link.CONNECTED) p else p.copy(quotaReading = null)).copy(stale = "${cur.id}|${p.id}" in stalePanes)
            out += Session(cur, shown, shownStatus(p), Pins.isPinned(pins, cur.id, p), true)
        }
        for (s in servers) {
            if (s.id == cur?.id) continue
            val watched = fleetStates[s.id]
            val list = watched?.panes?.let { panes ->
                if (watched.server.paneQuotaCommand == s.paneQuotaCommand) panes
                else panes.map { it.copy(quotaReading = null) }
            } ?: serverPanes[s.id].orEmpty().map { it.copy(quotaReading = null) }
            list.filter(::listed).forEach { p -> out += Session(s, p, shownStatus(p, s.id), Pins.isPinned(pins, s.id, p), false) }
        }
        val pending = out.map { it.server.id }.distinct().associateWith { pendingMessagePaneIds(it) }
        return out.map { session ->
            val serverId = session.server.id
            session.copy(pending = session.pane.id in pending[serverId].orEmpty(), blocked = paneBadgesBlocked(serverId))
        }.sortedWith(compareBy({ paneAttention(it.status, it.pending, it.blocked) }, { !it.pinned },
            { it.server.label.lowercase() }, { it.pane.tabLabel.lowercase() }))
    }

    /** 2.2.15: a server the Questions screen can't answer on now, and why (shown with a Reconnect action). */
    data class ServerProblem(val serverId: String, val label: String, val reason: String)

    fun serverProblems(): List<ServerProblem> = servers.mapNotNull { s ->
        val cur = current
        when {
            cur != null && s.id == cur.id -> when (link) {
                Link.CONNECTED -> null
                Link.RECONNECTING -> linkProblem?.let { ServerProblem(s.id, s.label, it) }
                Link.OFFLINE -> ServerProblem(s.id, s.label, "The connection is down.")
            }
            else -> fleetStates[s.id]?.error?.let { ServerProblem(s.id, s.label, it) }
        }
    }

    /** 2.2.15: the Reconnect action: the open server retries now; a watched one is looked at now, its back-off cleared. */
    fun reconnectServer(serverId: String) {
        if (serverId == current?.id) { if (link != Link.CONNECTED) retryNow() }
        else { fleet?.retryNow(serverId); fleet?.poke() }
        questionsFeed.poke()
    }

    /** Each server's state for the drawer: reachable or not, how long ago it was seen, how many agents. */
    data class ServerState(val server: Server, val reachable: Boolean?, val sessions: Int, val seenAt: Long?)

    fun serverStates(): List<ServerState> = servers.map { s ->
        when {
            s.id == current?.id -> ServerState(s, link == Link.CONNECTED, panes.count { it.agent != null }, System.currentTimeMillis())
            fleetStates[s.id] != null -> fleetStates[s.id]!!.let { st -> ServerState(s, st.error == null, st.panes.count { it.agent != null }, st.at) }
            serverPanes[s.id] != null -> ServerState(s, null, serverPanes[s.id]!!.count { it.agent != null }, null)
            else -> ServerState(s, null, 0, null)
        }
    }

    /** The model an agent last used, on any server, when the app knows it. */
    fun modelFor(serverId: String, paneId: String): String? =
        if (serverId == current?.id) modelLine(paneId) else modelCache[serverId]?.get(paneId)

    /** Bumped when another server's models are read, so the drawer redraws. */
    var modelsVersion by mutableStateOf(0)
        private set

    fun togglePin(server: Server, pane: Pane) {
        val pins = prefs.pinnedSessions.lines().filter { it.isNotBlank() }.toSet()
        prefs.pinnedSessions = com.billmongan.herdrdroid.store.Pins.toggle(pins, server.id, pane).joinToString("\n")
        pinVersion++
    }
    /** Bumped when pins change, so the drawer redraws. */
    var pinVersion by mutableStateOf(0)
        private set

    /** Pick the first agent in the highest-priority attention state. */
    private fun bestAgent(): String? {
        val pending = current?.id?.let { pendingMessagePaneIds(it) }.orEmpty()
        return panes.filter { it.agent != null }.minByOrNull { paneAttention(shownStatus(it), it.id in pending) }?.id
    }

    /** The herdr client for any server: the open one, or the watcher's. */
    internal fun clientFor(serverId: String): Herdr? = if (serverId == current?.id) herdr else fleet?.herdr(serverId)

    /** Which agent programs a server has, for the New session sheet. */
    suspend fun installedAgents(serverId: String): List<String> =
        runCatching { clientFor(serverId)?.installedAgents() }.getOrNull() ?: emptyList()

    var sessionBusy by mutableStateOf<String?>(null)
        private set

    /**
     * Starts [kind] in a new tab named [label] at [folder] on a server, sends [firstMessage] once it
     * is ready, and opens it. Nothing is installed and no folder is deleted, ever.
     */
    fun newSession(serverId: String, kind: String, folder: String, label: String, firstMessage: String?) {
        if (sessionBusy != null) return
        sessionBusy = "Starting $label…"
        viewModelScope.launch {
            try {
                val h = clientFor(serverId) ?: run { error = "Not connected to that server yet."; return@launch }
                val name = label.lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').take(32).let { if (it.firstOrNull()?.isLetter() == true) it else "a$it" }
                val ws = if (serverId == current?.id) mainWorkspace() else null
                val pane = h.startAgent(kind, folder.ifBlank { "~" }, label, name, ws)
                com.billmongan.herdrdroid.diag.DiagLog.log("session", "started $kind as \"$label\" on ${servers.firstOrNull { it.id == serverId }?.label}")
                if (!firstMessage.isNullOrBlank()) {
                    val p = h.panes().firstOrNull { it.id == pane }
                    if (p != null) h.sendMessage(p, firstMessage, clearBashMode = false)
                }
                drawerOpen = false
                if (serverId == current?.id) { refreshPanes(); openPane(pane, "new session") } else switchTo(serverId, pane)
            } catch (e: Exception) {
                error = "Couldn't start the session: ${e.message}"
            } finally {
                sessionBusy = null
            }
        }
    }

    internal suspend fun tmpScriptBytes(): ByteArray = withContext(kotlinx.coroutines.Dispatchers.IO) {
        getApplication<Application>().assets.open("tmp_pane.py").use { it.readBytes() }
    }

    private fun mainWorkspace(): String? = panes.groupingBy { it.workspaceId }.eachCount().maxByOrNull { it.value }?.key

    /** Closes a session's tab (ending its agent). Its folder and files are never touched. */
    /** Closes a session's tab (ending its agent). Its folder and files are never touched. */
    fun closeSession(serverId: String, pane: Pane) = closeTabFlow(serverId, pane, guarded = false)

    /** The temporary-pane close: the guarded route only, never the generic one. */
    fun closeTmpSession(serverId: String, pane: Pane) = closeTabFlow(serverId, pane, guarded = true)


    internal suspend fun sendToNewTmpPane(request: TmpSendRequest): TmpSendOutcome = tmpSendFlow.send(request)

    /**
     * The registry snapshot the drawer menu checks before offering the temporary close: a fresh
     * pinned `tmp_pane.py status` read for [serverId], matched on both label and tab id. Null
     * (unknown registry) offers nothing; an unregistered pair offers nothing either.
     */
    suspend fun refreshTmpClose(serverId: String, pane: Pane): Boolean {
        val h = clientFor(serverId) ?: return false
        val connection = h.connectionIdentity ?: return false
        val entries = try {
            h.tmpEntries(connection, tmpScriptBytes())
        } catch (e: com.billmongan.herdrdroid.ssh.ConnectionChanged) {
            // The link was replaced between the identity read and the call: read again unpinned, so
            // the refreshed identity is used instead of reporting the registry unknown.
            h.tmpEntries(null, tmpScriptBytes())
        } ?: return false
        return com.billmongan.herdrdroid.herdr.TmpPane.canCloseTmpPane(entries, pane.tabLabel, pane.tabId)
    }


    fun openTmpPane(
        serverId: String, agent: String, model: String? = null, owner: String = "-", card: String = "-", workspace: String? = null,
    ) {
        val h = clientFor(serverId) ?: return
        val connection = h.connectionIdentity ?: return
        viewModelScope.launch {
            tmpOpener.openOnce(tmpOpenerPort(h), connection, tmpScriptBytes(), agent, model, owner, card, workspace, serverId)
        }
    }

    fun reconcileTmpPane(serverId: String) {
        val h = clientFor(serverId) ?: return
        val connection = h.connectionIdentity ?: return
        viewModelScope.launch { tmpOpener.reconcile(tmpOpenerPort(h), connection, tmpScriptBytes(), serverId) }
    }

    fun clearTmpOpenState(serverId: String) { tmpOpener.resetIfFinished(serverId) }

    fun refreshTmpProbe(serverId: String) = launchTmpProbeRefresh(
        viewModelScope, serverId, tmpProbeStore, ::clientFor, ::tmpScriptBytes,
    ) { sid, res -> tmpProbeServerId = sid; tmpProbeResult = res }

    internal fun tmpProbeFor(serverId: String): TmpProbeResult? =
        if (tmpProbeServerId == serverId) tmpProbeResult else null
    private fun closeTabFlow(serverId: String, pane: Pane, guarded: Boolean) {
        // Pinned at the confirm tap: this client, its connection, and the tab's panes refuse new
        // sends from now on (2.0.1 finding 2).
        val h = clientFor(serverId) ?: return
        val connection = h.connectionIdentity ?: run { error = "Couldn't close it: not connected."; return }
        val known = if (serverId == current?.id) panes else fleetStates[serverId]?.panes.orEmpty()
        val pending = if (guarded) paneClose.confirmTmp(serverId, pane, connection, known)
            else paneClose.confirm(serverId, pane, connection, known)
        viewModelScope.launch {
            val port = object : PaneClose.Port {
                override suspend fun panes(connection: Any) = h.panesOn(connection)
                override suspend fun closeTab(tabId: String, connection: Any) = h.closeTabOn(tabId, connection)
                override suspend fun tmpEntries(connection: Any) =
                    h.tmpEntries(connection, tmpScriptBytes())
                override suspend fun closeTmp(tabId: String, label: String, connection: Any) {
                    val entries = tmpEntries(connection) ?: throw com.billmongan.herdrdroid.herdr.TmpCloseAmbiguous(Exception("registry unknown"))
                    h.closeTmp(tabId, label, connection, tmpScriptBytes(), entries)
                }
                override suspend fun tmpStatusGone(label: String, tabId: String, connection: Any) =
                    h.tmpStatusGone(label, tabId, connection, tmpScriptBytes())
            }
            val result = if (guarded) paneClose.runGuarded(pending, port) else paneClose.run(pending, port)
            when (result.outcome) {
                PaneClose.Outcome.CLOSED -> {
                    com.billmongan.herdrdroid.ui.clearClosedDrafts(this@AppViewModel, pending.marked)
                    com.billmongan.herdrdroid.diag.DiagLog.log("session", "closed \"${pane.tabLabel}\"")
                }
                PaneClose.Outcome.CHANGED ->
                    error = "Not closed: the session changed or the connection was replaced. Check it and try again."
                PaneClose.Outcome.FAILED ->
                    error = "Couldn't close it: ${result.failure?.message}"
            }
            if (serverId == current?.id) {
                refreshPanes()
                if ((screen as? Screen.Agent)?.paneId == pane.id) bestAgent()?.let { openPane(it, "after closing") } ?: run { screen = Screen.Tabs; drawerOpen = true }
            }
        }
    }

    /** Whether a session on that server can be renamed (herdr-core cannot). */
    fun canRename(serverId: String): Boolean =
        clientFor(serverId)?.canRename ?: (servers.firstOrNull { it.id == serverId }?.backend != "core")

    fun renameSession(serverId: String, pane: Pane, label: String) {
        val completePanes = completeServerPanes(serverId)
        // Only migrate legacy label-keyed pins when the inventory is complete, so a partial snapshot cannot consume a shared-label pin.
        if (completePanes != null) {
            prefs.pinnedSessions = com.billmongan.herdrdroid.store.Pins.migrate(prefs.pinnedSessions.lines().filter { it.isNotBlank() }.toSet(), serverId, completePanes).joinToString("\n")
        }
        // Only permit whole-tab rename when a complete inventory proves this pane is alone in its tab; otherwise use pane-scoped rename.
        val panesInTab = completePanes?.count { it.tabId == pane.tabId } ?: 2
        viewModelScope.launch {
            val h = clientFor(serverId) ?: return@launch
            runCatching { h.renameSession(pane, label, panesInTab) }.onFailure { error = "Couldn't rename it: ${it.message}" }
            if (serverId == current?.id) refreshPanes()
        }
    }

    /**
     * At startup: no servers, the server screen; otherwise the last agent, on its server, when that
     * server signs in without asking; otherwise the server screen.
     */
    /** True while startup is still looking for a server that answers; the app shows "Opening your agents". */
    var starting by mutableStateOf(false)
        private set
    var startingOn by mutableStateOf<String?>(null)
        private set

    /** "Servers" pressed on the opening screen: stop trying and show the server list. */
    fun cancelStarting() {
        starting = false
        connectJob?.cancel()
        connecting = false
    }

    fun autoOpen() {
        if (servers.isEmpty() || current != null || connecting || starting) return
        val lastAgent = prefs.lastAgent ?: run {
            error = "Could not read the last opened agent. Choose a server to continue."
            screen = Screen.Servers
            return
        }
        val (sid, pid) = lastAgent.split("|", limit = 2).let { it.first() to it.getOrNull(1) }
        // The last agent's server first, then every other server that signs in without asking.
        // One that is down (a WebSocket server that is off, say) just moves on to the next; the
        // drawer still lists it as unreachable, and opening it later tries it again.
        val silent = servers.filter { canSignInSilently(it) && it.fingerprint != null }
        val order = silent.filter { it.id == sid } + silent.filter { it.id != sid }.sortedBy { it.overWebSocket }
        if (order.isEmpty()) return
        starting = true
        viewModelScope.launch {
            try {
                for (s in order) {
                    startingOn = s.label
                    error = null
                    pendingOpen = pid?.takeIf { s.id == sid }
                    connect(s, savedPassword(s), remember = false, openAgent = true)
                    connectJob?.join()
                    // A server waiting on a choice (which herdr to use, a new host key) stops here.
                    if (current != null || pendingBackendChoice != null || pendingHostKey != null) return@launch
                    com.billmongan.herdrdroid.diag.DiagLog.log("start", "${s.label} didn't answer at startup; trying the next server")
                }
                // No server answered: only now the server screen, with the last error on it; unless
                // Back already took the user to the main screen (pre-review L9), which stays.
                if (screen != Screen.Home) screen = Screen.Servers
            } finally {
                starting = false
                startingOn = null
            }
        }
    }

    // -- Send when idle --------------------------------------------------------------------------

    data class QueuedPrompt(val id: Long, val serverId: String, val paneId: String, val text: String,
                            /** The pane's agent when it was queued (2.2.20: for every agent): it never goes to another one (see [agentGone]). */
                            internal val writtenFor: Pane? = null,
                            /** 2.2.20: another agent was in the pane at the last check; a second check in a row takes the message back. */
                            internal val agentAway: Boolean = false,
                            /** 2.2.20: handed to the send that types it, so Remove and Edit come too late. */
                            internal val leaving: Boolean = false,
                            /** 2.2.7: Send now is sending it (Ctrl+B first, or the message); the idle loop leaves it. */
                            val sending: Boolean = false,
                            /** 2.2.7: a Send now write failed after it may have reached the computer: never sent again by itself. */
                            val mayHaveSent: Boolean = false,
                            /** 2.2.7: why Send now didn't send it, shown on its row. */
                            val note: String? = null,
                            /** 2.2.7: the Send now attempt that owns the row while [sending] (pre-review M2). */
                            internal val sendToken: Long = 0L,
                            /** 2.2.7: when [sending] began; a row stuck sending past [SENDING_STALE_MS] is free again (pre-review L1). */
                            internal val sendingSince: Long = 0L,
                            /** 2.2.7: a send of it failed; it waits for a tap (Send immediately) instead of the idle loop (pre-review M4). */
                            val needsTap: Boolean = false,
                            /**
                             * 2.2.8 (Codex's review 1): the pane's occupant when the message was queued behind an open
                             * question; it goes only to that occupant (see [occupantChanged]).
                             */
                            internal val occupant: Pane? = null,
                            /** 2.2.20: a "! command" run while the link was down: it goes only through Execute's own guarded write. */
                            internal val command: Boolean = false,
                            /** 2.2.20: for a [command], on the clock that counts sleep: when it was asked for, its last try, and how many tries. */
                            internal val askedAt: Long = android.os.SystemClock.elapsedRealtime(),
                            internal val triedAt: Long = 0L,
                            internal val tries: Int = 0,
                            /** 2.2.20: for a [command]: a "!" alone in the agent's box is this row's own, from a try that broke off. */
                            internal val ownBang: Boolean = false) {
        /** 2.2.20: nothing sends it without a tap, so it holds the later rows of its pane too. */
        internal val stuck: Boolean get() = (needsTap || mayHaveSent) && !inFlight()

        /** 2.2.20: what its row calls "Sending now"; a command tried again keeps its queued title. */
        internal val showsSending: Boolean get() = inFlight() && (!command || tries <= 1)

        /** 2.2.8: what a bound row's send carries to the write (see [BoundSend]); null for an unbound row. */
        internal fun bound(): BoundSend? = occupant?.let { BoundSend(it, text, id) }

        /** Being sent now; false once [SENDING_STALE_MS] pass, when the attempt was dropped without a word. */
        fun inFlight(now: Long = System.currentTimeMillis()): Boolean = sending && now - sendingSince < SENDING_STALE_MS

        companion object {
            /** 2.2.7: how long a Send now row may show "Sending now" before it counts as dropped (an upload may take two minutes). */
            const val SENDING_STALE_MS = 5 * 60_000L

            /** 2.2.20: how often a "! command" at the head of its queue tries a pane that looks ready, and how long it may wait before it needs a tap. */
            internal const val COMMAND_RETRY_MS = 15_000L
            internal const val COMMAND_WAIT_MS = 60 * 60_000L
        }
    }

    var queued by mutableStateOf<List<QueuedPrompt>>(emptyList())
        private set
    private var queueJob: Job? = null

    /**
     * 2.2.14 (Bill: "HerdrDroid still says 'updated' and refuses input even though no question is active"):
     * herdr's blocked status can outlast the question. A screen read just now that shows no dialog the
     * app knows, no menu row, and the agent's own input line drawn and empty is the agent at its composer,
     * not a question, so the stale status alone no longer holds a message. Anything unsure still holds.
     */
    internal fun staleNeedsYouScreen(agent: String?, screen: String, paneId: String? = null): Boolean {
        // Hermes keeps its own checked route (its gateway and usage reads); agent prompt refuses its blocked pane.
        if (agent == null || agent == "hermes" || screen.isBlank()) return false
        val phone = forPhone(screen)
        if (detectPrompt(phone, false, agent, paneId?.let(::versionOf)) != null) return false
        if (com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(phone) != null) return false
        if (com.billmongan.herdrdroid.herdr.composerDraftOf(screen, agent) != null) return false
        return com.billmongan.herdrdroid.herdr.inputLineOf(screen, agent) == ""
    }

    internal fun blocksNormalSend(pane: Pane, screen: String, liveOpenCode: Boolean = false,
        /** 2.2.14: [screen] was read just now from the pane, so a stale blocked status may be judged by it. */
        freshScreen: Boolean = false): Boolean =
        // 2.2.0: herdr keeps an OpenCode pane blocked after a failed turn (and after /new); its empty
        // input box with no dialog on this screen is not a question, so the message may go in.
        (pane.status == Status.NEEDS_YOU && !(isOpenCode(pane.agent) &&
            ((liveOpenCode && openCodeEmptyComposer(screen)) || com.billmongan.herdrdroid.herdr.openCodeComposerEmpty(screen))) &&
            !(freshScreen && staleNeedsYouScreen(pane.agent, screen, pane.id))) ||
            openCodeBackgroundDrawer(pane.agent, screen) ||
            (pane.agent == "codex" && codexHooksBrowserPassive(screen)) ||
            usageDialogShown(pane.agent, screen) ||
            (pane.agent == "hermes" && hermesUsageWaiting(screen)) ||
            (pane.agent != null && detectPrompt(forPhone(screen), false, pane.agent, versionOf(pane.id)) != null)

    internal fun openCodeComposerIsCurrent(pane: Pane): Boolean = openCodeComposerTarget?.let {
        paneReadProblem == null && paneTextPane == pane.id && pane.scrollOffset == 0 &&
            it.pane.sameCardOccupant(pane) && it.isCurrent(it.client)
    } == true

    private fun codexSteeringIsCurrent(pane: Pane): Boolean = codexSteeringTarget?.let {
        foreground && paneReadProblem == null && paneTextPane == pane.id && pane.scrollOffset == 0 &&
            it.pane.sameCardOccupant(pane) && it.isCurrent(it.client)
    } == true

    internal fun queuedSendAvailable(pane: Pane?, status: Status, screen: String): Boolean =
        com.billmongan.herdrdroid.herdr.nativeQueuedSendAvailable(pane?.agent, status, screen,
            codexSteeringProven = pane != null && codexSteeringIsCurrent(pane))

    internal fun currentHermesUsage(pane: Pane): HermesUsageRead? = hermesUsageRead?.takeIf {
        foreground && paneReadProblem == null && paneTextPane == pane.id && pane.scrollOffset == 0 &&
            it.target.pane.sameCardOccupant(pane) && it.target.isCurrent(it.target.client)
    }

    // A normal Hermes footer and an empty editor, not just a '>' row in output. Never take this
    // exceptional route through a draft, even for Force send.
    internal fun emptyHermesUsageComposer(screen: String): Boolean {
        val bottom = com.billmongan.herdrdroid.herdr.stripAnsi(screen).lines().asReversed().asSequence().map { it.trim() }
            .filter { it.isNotBlank() && !it.all { c -> c in "─━═" } }.take(2)
            .toList()
        return bottom.size == 2 && bottom[0].startsWith("☤ ") &&
            (bottom[1].startsWith('❯') || bottom[1].startsWith('›')) &&
            com.billmongan.herdrdroid.herdr.inputLineOf(screen, "hermes") == ""
    }

    /**
     * A wait from Hermes's gateway that could be this pane's own (2.1.5, Bill: "hermes thinks there
     * is a question right now but there is not and so it is stuck"): any conversation waiting, unless
     * every wait is proven to belong to another stored conversation ([hermesWaitsAreElsewhere]). A
     * Telegram or cron turn left on an open approval must not hold an idle pane whose screen asks
     * nothing; the screen's own question, and herdr's blocked status, still hold it.
     */
    private fun hermesGatewayHolds(pane: Pane): Boolean =
        pane.agent == "hermes" && hermesState == Status.NEEDS_YOU && !hermesWaitsAreElsewhere(pane)

    fun hasPendingQuestion(pane: Pane): Boolean {
        if (hermesGatewayHolds(pane)) return true
        val effective = if (pane.status == Status.NEEDS_YOU && currentHermesUsage(pane)?.composerReady == true)
            pane.copy(status = Status.IDLE) else terminalAnswerStatus(pane, current?.id)?.let { pane.copy(status = it) } ?: pane
        return blocksNormalSend(effective, if (paneTextPane == pane.id && paneReadProblem == null) paneText else "",
            openCodeComposerIsCurrent(pane), freshScreen = paneTextPane == pane.id && paneReadProblem == null)
    }

    internal fun waitingForHermesComposer(paneId: String): Boolean = pane(paneId)?.agent == "hermes" &&
        paneTextPane == paneId && paneReadProblem == null && hermesUsageWaiting(paneText)

    private data class OpenCodeSendRead(val pane: Pane, val connection: Any, val text: String)

    private fun checkedSendBlocked(pane: Pane, screen: String, checked: OpenCodeSendRead?): Boolean {
        if (hermesGatewayHolds(pane)) return true
        val recovered = pane.agent == "hermes" && checked != null &&
            pane.status in hermesUsageSendStates && checked.pane.status in hermesUsageSendStates && emptyHermesUsageComposer(screen) &&
            (hermesUsageEnd(screen) != null || currentHermesUsage(pane)?.target?.connection === checked.connection)
        // Keep the checked pane's true status for transport: agent prompt rejects blocked panes.
        // Only this fresh empty-composer check permits the guarded text/Enter route in that case.
        fun blocked(p: Pane) = blocksNormalSend(
            if (recovered && p.status == Status.NEEDS_YOU) p.copy(status = Status.IDLE) else p,
            screen, checked != null, freshScreen = true,
        )
        return blocked(pane) || checked?.pane?.let { blocked(it) } == true
    }

    private val hermesUsageSendStates = setOf(Status.NEEDS_YOU, Status.IDLE, Status.DONE)

    private suspend fun readOpenCodeForSend(h: Herdr, expected: Pane): OpenCodeSendRead? {
        val connection = h.connectionIdentity ?: return null
        val server = current?.id ?: return null
        if (!com.billmongan.herdrdroid.herdr.hasStableOccupant(expected)) return null
        fun sameTarget() = herdr === h && h.connectionIdentity === connection && current?.id == server &&
            pane(expected.id)?.sameCardOccupant(expected) == true
        if (!sameTarget()) return null
        val fresh = h.cardPane(expected.id, connection) ?: return null
        if (!fresh.sameCardOccupant(expected) || !sameTarget()) return null
        val text = h.readStyledViewport(expected.id, connection)
        return OpenCodeSendRead(fresh, connection, text).takeIf { text.isNotBlank() && sameTarget() }
    }

    /**
     * 2.2.8 (Codex's review 1): a message queued behind a question goes only to the occupant it was
     * queued for. When another agent or session holds the pane now, it leaves the queue and goes back
     * to the message box, with a note, and is never sent to the new occupant. True when it was moved.
     */
    private fun occupantChanged(q: QueuedPrompt, now: Pane): Boolean {
        val bound = q.occupant ?: return false
        if (bound.sameCardOccupant(now)) return false
        agentGone(q)
        return true
    }

    /** The agent [q] was written for left its pane: nothing is sent, and the text goes back to the message box. */
    private fun agentGone(q: QueuedPrompt) {
        leaveQueue(q.id)
        if (sendNowConfirm?.id == q.id) sendNowConfirm = null
        if (resendConfirm?.id == q.id) resendConfirm = null
        val draft = composerDraft(q.paneId)
        setComposerDraft(q.paneId, if (draft.isBlank()) q.text else draft.trimEnd() + "\n" + q.text)
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${q.paneId}: the pane's occupant changed; the queued message went back to the draft")
        paneFlash(q.serverId, q.paneId, QUEUED_OCCUPANT_CHANGED, was = null)
    }

    /**
     * Holds a message until the pane's agent is ready, then sends it. [behindQuestion]: queued while a
     * question is open (2.2.8), so bound to the pane's occupant now.
     */
    fun enqueue(
        paneId: String,
        text: String,
        behindQuestion: Boolean = false,
        displayedPane: Pane? = null,
        displayedServer: String? = null,
        command: Boolean = false,
    ): Boolean {
        val serverId = current?.id ?: return false
        if (text.isBlank()) return false
        if (refuseUnconfirmedSend(paneId, text)) return false
        val now = pane(paneId)
        if (behindQuestion && (displayedServer != serverId || displayedPane == null ||
                (displayedPane.terminalId.isNullOrBlank() && displayedPane.sessionId.isNullOrBlank()) ||
                now?.sameCardOccupant(displayedPane) != true)) {
            flashNote(QUEUED_OCCUPANT_CHANGED)
            return false
        }
        queued = queued + QueuedPrompt(System.nanoTime(), serverId, paneId, text, now,
            occupant = displayedPane?.takeIf { behindQuestion }, command = command)
        saveDrafts()
        startQueue()
        return true
    }

    /** Whether any pane's oldest row can go without a tap. */
    private fun queueMoves(server: String? = null): Boolean =
        queued.groupBy { it.serverId to it.paneId }.any { (key, rows) -> (server == null || key.first == server) && !rows.first().stuck }

    /**
     * 2.2.20: the loop behind the queue, running only while some row can go by itself; every change to a row starts it
     * again. In front it reads the pane list every 3 s. Behind, it has no reads of its own: it looks when Watching's
     * own read brings a new list, and not at all without Watching.
     */
    private fun startQueue() {
        if (queueJob?.isActive == true || !queueMoves()) return
        queueJob = viewModelScope.launch {
            while (isActive && queueMoves()) {
                val seen = paneListRead.value
                delay(3_000)
                if (!foreground) paneListRead.first { it != seen }
                if (link != Link.CONNECTED || !queueMoves(current?.id)) continue
                if (foreground) refreshPanes()
                if (link == Link.CONNECTED) queuePass()
            }
        }
    }

    /**
     * 2.2.20: what the queue takes [p] to be doing. The only place that decides it, for Send ([sendWaits]), the queue's
     * own pass, Send immediately and the menu actions that wait in the same line.
     * herdr calls Claude Code working while only its background agents run; its title's idle mark
     * ([com.billmongan.herdrdroid.herdr.inputStatus]) or, for the pane on screen, its free input box says otherwise.
     */
    internal fun queueStatus(p: Pane): Status {
        val listed = com.billmongan.herdrdroid.herdr.inputStatus(p)
        if (listed != Status.WORKING || !takesInputDuringBackgroundWork(p.agent) || paneTextPane != p.id || paneReadProblem != null) return listed
        return com.billmongan.herdrdroid.herdr.inputStatus(p, paneText)
    }

    /**
     * One pass (2.2.20): a pane's messages, "! commands" and menu actions ([menuPlace]) go strictly in the order asked
     * for, one a pass, and the next only when a list read after the last one went shows the agent ready again. The
     * oldest row that has to wait holds the later ones of its pane, never another pane's.
     */
    private fun queuePass() {
        val server = current?.id ?: return
        val looked = HashSet<String>()
        for (row in queued.toList()) {
            val q = queuedById(row.id) ?: continue
            if (q.serverId != server || !looked.add(q.paneId)) continue
            val p = pane(q.paneId)
            if (p == null) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - paneAway.getOrPut(ck(q.paneId)) { now } >= PANE_AWAY_MS) paneClosed(server, q.paneId)
                continue
            }
            paneAway.remove(ck(p.id))
            // 2.2.7: never behind a Send now in flight, after one that may have gone in, or one that failed.
            if (q.stuck || queued.any { it.serverId == server && it.paneId == q.paneId && it.inFlight() }) continue
            // A row that went back to the message box holds nothing: the pane's next one is looked at now.
            if (occupantChanged(q, p)) { looked.remove(q.paneId); continue }
            if (hermesUnconfirmed(p.id)) continue
            if (q.writtenFor.otherHarness(p)) {
                queued.filter { it.serverId == server && it.paneId == p.id && it.writtenFor.otherHarness(p) }
                    .forEach { if (q.agentAway) agentGone(it) else updateQueued(it.id) { r -> r.copy(agentAway = true) } }
                continue
            }
            if (q.agentAway) updateQueued(q.id) { it.copy(agentAway = false) }
            val waitingSends = pendingSends.any { it.isFor(server, p.id) && (it.waiting || it.awaitingLink) }
            // A command whose own "!" stands in the box goes on first: messages wait for that "!" to go.
            if (settling(p.id) || menuAhead(p.id, q.id) || (!q.ownBang && waitingSends) || heldNeedsTap(p.id)) continue
            // 2.2.0: an OpenCode pane herdr keeps blocked with no dialog on screen counts as ready; the send still checks.
            // 2.2.15: a Claude pane whose only activity is a background task takes it now.
            // A command is still attempted on a working background-input pane: its guarded write re-reads the live
            // screen and refuses a running turn or a draft, so the queue must not depend on the app's own last read
            // (which is absent right after a reconnect, where nothing has read the chat yet).
            val ready = queueStatus(p).let { it == Status.IDLE || it == Status.DONE } ||
                (q.command && p.status == Status.WORKING && takesInputDuringBackgroundWork(p.agent)) ||
                p.status == Status.NEEDS_YOU && (currentHermesUsage(p)?.composerReady == true || p.openCodeStaleBlock ||
                    // 2.2.14: herdr still says blocked, but the open pane's latest read shows its empty composer and no dialog.
                    paneTextPane == p.id && paneReadProblem == null && staleNeedsYouScreen(p.agent, paneText, p.id))
            if (!ready || hasPendingQuestion(p) || waitingForHermesComposer(p.id)) continue
            if (q.command) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - q.askedAt > QueuedPrompt.COMMAND_WAIT_MS)
                    updateQueued(q.id) { it.copy(needsTap = true, note = "Not run: it waited for over an hour. Tap Send immediately to run it now.") }
                else if (q.tries == 0 || now - q.triedAt >= QueuedPrompt.COMMAND_RETRY_MS) runQueuedCommand(q, p)
                continue
            }
            leaveQueue(q.id)
            sendMessage(p, q.text, bound = q.bound())
            handOver(server, p.id)
        }
    }

    /** Something was just sent to [paneId]: what comes next waits until a list read after it went ([settling]). */
    private fun handOver(server: String, paneId: String) {
        handingOver["$server|$paneId"] = viewModelScope.launch {
            // Behind the send in the pane's lane; a long text takes it twice, for its file and for its line.
            repeat(2) { paneDispatch.run(server to paneId) { } }
            settledAt["$server|$paneId"] = android.os.SystemClock.elapsedRealtime()
        }
    }

    /** A second quick Send to [pane] waits for what this one starts. Steer asks for no wait, and a plain shell has no turns. */
    private fun handOver(pane: Pane) { if (!pane.agent.isNullOrBlank()) current?.id?.let { handOver(it, pane.id) } }

    /** A held message for [paneId] failed and waits for a tap: what was written after it waits too, as behind a failed row. */
    internal fun heldNeedsTap(paneId: String): Boolean = pendingSends.any { it.isFor(current?.id, paneId) && it.canResend && it.held != null }

    /** By "server|pane": since when a pane with queued rows is in no list. */
    private val paneAway = mutableMapOf<String, Long>()
    /** A pane out of the list this long is closed, not just missing from one odd read. */
    private val PANE_AWAY_MS = 60_000L

    /** The queued rows of a closed pane show nowhere: their text becomes that pane's draft, and a note says what did not go. */
    private fun paneClosed(server: String, paneId: String) {
        paneAway.remove("$server|$paneId")
        val text = queued.filter { it.serverId == server && it.paneId == paneId }.onEach { leaveQueue(it.id) }.joinToString("\n") { it.text }
        setComposerDraft(paneId, listOf(composerDraft(paneId).trimEnd(), text).filter { it.isNotBlank() }.joinToString("\n"))
        flash("Not sent, because its pane was closed: ${text.take(200)}")
    }

    /** By "server|pane": the queue's send still being typed, and when the last thing from the queue went in. */
    private val handingOver = mutableMapOf<String, Job>()
    private val settledAt = mutableMapOf<String, Long>()

    /** The queue gave [paneId] something, and no pane list read since can show yet whether the agent is ready again. */
    private fun settling(paneId: String): Boolean = handingOver[ck(paneId)]?.isActive == true ||
        settledAt[ck(paneId)]?.let { paneListRead.value.begun < it + SETTLE_MS } == true

    /** How long an agent gets to show that it took what was typed. */
    private val SETTLE_MS = 2_000L

    /** Skip this app's idle wait. Normal screen and input guards still apply. */
    fun sendQueuedImmediately(row: QueuedPrompt) {
        // 2.2.7: by id (a row's copy may be older than its note), and never while Send now is sending it.
        val q = queued.firstOrNull { it.id == row.id } ?: return
        if (q.inFlight() || q.serverId != current?.id) return
        if (q.mayHaveSent) { askQueuedResend(q); return }
        val target = pane(q.paneId) ?: return flash(PANE_NOT_LISTED)
        if (hermesUnconfirmed(target.id)) {
            leaveQueue(q.id)
            keepUnconfirmedDraft(target.id, q.text)
            flash(hermesUnconfirmedNote)
            return
        }
        if (occupantChanged(q, target)) return
        if (q.writtenFor.otherHarness(target)) return offerQueuedAnyway(q.writtenFor, target, on(q.serverId)) {
            if (queued.any { it.id == q.id }) { leaveQueue(q.id); sendMessage(target, q.text, bound = q.bound()) } }
        if (waitingForHermesComposer(target.id)) {
            flash("Waiting for Hermes to return to its composer after Usage.")
            return
        }
        if (waitsForLink(q.id)) return
        if (hasPendingQuestion(target)) {
            flash("Answer the pending question before sending.")
            return
        }
        leaveQueue(q.id)
        sendMessage(target, q.text, bound = q.bound())
    }

    // A Send anyway's validity.
    internal fun on(server: String?) = { !locked && current?.id == server }

    /**
     * Remove on a queued message. True when it is gone and will never be sent. 2.2.20: one that is being typed, or
     * that already left, stays where it shows and says so there.
     */
    fun cancelQueued(q: QueuedPrompt): Boolean {
        val now = queuedById(q.id)
        if (now == null || now.leaving && now.inFlight()) {
            if (now != null) sayOnRow(q.id, ON_ITS_WAY)
            // Its greyed copy in the chat, which outlives the row.
            val sent = pendingSends.lastOrNull { it.isFor(q.serverId, q.paneId) && it.text == q.text }
            if (sent != null) sayOnRow(sent.id, ON_ITS_WAY) else if (now == null) flash(ON_ITS_WAY)
            return false
        }
        leaveQueue(q.id)
        if (sendNowConfirm?.id == q.id) cancelSendNow()
        return true
    }

    /** Edit on a queued message (2.2.20): its text for the message box, or null when it already left (its row says so). */
    fun editQueued(q: QueuedPrompt): String? = if (cancelQueued(q)) q.text else null

    private fun leaveQueue(id: Long) {
        queuedById(id)?.takeIf { it.leaving }?.let { settledAt["${it.serverId}|${it.paneId}"] = android.os.SystemClock.elapsedRealtime() }
        queued = queued.filterNot { it.id == id }
        saveDrafts()
        startQueue()
    }

    // -- Send now (2.2.7) ---------------------------------------------------------------------------

    /** The queued message waiting on the Force Send confirmation, or null. */
    var sendNowConfirm by mutableStateOf<QueuedPrompt?>(null)
        private set

    private fun queuedById(id: Long) = queued.firstOrNull { it.id == id }
    private fun updateQueued(id: Long, change: (QueuedPrompt) -> QueuedPrompt) {
        // Its text never changes, so there is nothing to save.
        queued = queued.map { if (it.id == id) change(it) else it }
        startQueue()
    }

    /**
     * "Send immediately" on a queued message: its button and its long-press entry. Every send guard still applies (a question, a
     * panel, a draft, the link); then the route ([com.billmongan.herdrdroid.herdr.sendNowRoute]):
     * an idle agent gets it at once; a Claude Code command showing its background hint is moved to
     * the background with Ctrl+B first; a working Claude Code asks first (Force Send); any other
     * working agent keeps it queued and says why. It leaves the queue only once delivered.
     */
    fun sendQueuedNow(q: QueuedPrompt) {
        val item = queuedById(q.id) ?: return
        if (item.inFlight() || item.serverId != current?.id) return
        // Pre-review L3: a message that may already have reached the agent is sent again only after a confirmation.
        if (item.mayHaveSent && resendConfirm?.id != item.id) { askQueuedResend(item); return }
        if (item.mayHaveSent) { resendConfirm = null; updateQueued(item.id) { it.copy(mayHaveSent = false) } }
        val target = pane(item.paneId) ?: return sayOnRow(item.id, PANE_NOT_LISTED)
        if (occupantChanged(item, target)) return
        if (item.writtenFor.otherHarness(target)) return agentGone(item)
        if (waitingForHermesComposer(target.id)) { sayOnRow(item.id, "Waiting for Hermes to return to its composer after Usage."); return }
        if (waitsForLink(item.id)) return
        if (hasPendingQuestion(target)) {
            // 2.2.19 (Bill): Terminal view sent this same message while Chat held it. The Chat view's screen
            // read can be old or missing, so a blocked status is judged once more by a read made right now.
            val h = herdr ?: return
            val connection = h.connectionIdentity
            val server = current?.id
            // Mark the row in flight before the read suspends, so a second tap or the auto-send skips it.
            val token = System.nanoTime()
            updateQueued(item.id) { it.copy(sending = true, sendingSince = System.currentTimeMillis(), sendToken = token) }
            fun release(why: String) {
                updateQueued(item.id) { if (it.sendToken == token) it.copy(sending = false) else it }
                sayOnRow(item.id, why)
            }
            viewModelScope.launch {
                val fresh = connection?.let { runCatching { h.readStyledViewport(target.id, it) }.getOrNull() }.orEmpty()
                val row = queuedById(item.id)?.takeIf { it.sendToken == token } ?: return@launch
                val now = pane(target.id)
                if (fresh.isBlank() || now == null || !now.sameCardOccupant(target) || herdr !== h || current?.id != server ||
                    link != Link.CONNECTED || waitingForHermesComposer(now.id) || blocksNormalSend(now, fresh, freshScreen = true)) {
                    release("Answer the pending question before sending.")
                    waitsForLink(item.id)
                } else {
                    updateQueued(row.id) { it.copy(sending = false) }
                    routeQueuedNow(row, now, fresh)
                }
            }
            return
        }
        routeQueuedNow(item, target, if (paneTextPane == target.id && paneReadProblem == null) paneText else "")
    }

    /**
     * 2.2.20: a tap with the link down keeps the row queued and
     * says nothing more, since the row says it waits for the connection; it goes by itself after. False when connected.
     */
    private fun waitsForLink(id: Long): Boolean {
        if (!linkDown) return false
        updateQueued(id) { it.copy(needsTap = false, note = null) }
        return true
    }

    /**
     * A "! command" for [pane] (2.2.20):
     * a row in the queue, for this same agent session only, tried at once unless something sent before it still has to go ([goesBehind]).
     * What can't go now waits there like any message. Null when it could not be queued; else the row's id.
     */
    internal fun executeCommand(pane: Pane, text: String, onRow: (Long) -> Unit = {}): Long? {
        val ahead = goesBehind(pane)
        if (!com.billmongan.herdrdroid.herdr.BangCommands.sendable(text.trim())) { flashNote(com.billmongan.herdrdroid.herdr.BangCommands.HIDDEN); return null }
        if (!enqueue(pane.id, text.trim(), behindQuestion = true, displayedPane = pane, displayedServer = current?.id, command = true)) return null
        val row = queued.last()
        onRow(row.id)
        if (!ahead) pane(pane.id)?.let { runQueuedCommand(row, it) }
        return row.id
    }

    /**
     * Types a queued "! command" through the guarded write. A busy agent or a draft keeps it waiting; a write that may
     * have gone in is never repeated by itself. [force] is Send immediately: Claude Code takes it while a turn runs.
     */
    private fun runQueuedCommand(q: QueuedPrompt, p: Pane, force: Boolean = false) {
        val h = herdr ?: return
        val origin = CardTarget(h, h.connectionIdentity ?: return, q.serverId, paneVisit, p)
        if (!foreground || occupantChanged(q, p)) return
        updateQueued(q.id) {
            it.copy(sending = true, leaving = true, sendingSince = System.currentTimeMillis(), needsTap = false,
                triedAt = android.os.SystemClock.elapsedRealtime(), tries = it.tries + 1)
        }
        var why: Herdr.BangSend? = null
        var started = false
        runGuardedPaneWrite(origin, { result ->
            fun back(note: String?, tap: Boolean, maybe: Boolean = false) = updateQueued(q.id) {
                it.copy(sending = false, leaving = false, needsTap = tap, mayHaveSent = maybe, note = note)
            }
            val unknown = result == LoginResult.MAYBE_SENT || started && why == null
            // Nothing of it was typed this time, and an earlier try did not leave that open either.
            if (result != LoginResult.SENT && !unknown && !q.mayHaveSent) bangCards.endRow(q.id, ran = false)
            when {
                result == LoginResult.SENT -> {
                    com.billmongan.herdrdroid.diag.DiagLog.log("command", "submitted ${p.id} composer")
                    if (why == Herdr.BangSend.UNCONFIRMED) back(com.billmongan.herdrdroid.questions.bangUnconfirmed(p.agentName), tap = true, maybe = true)
                    else { bangCards.endRow(q.id, ran = true); leaveQueue(q.id) }
                }
                // A write that broke off says nothing about whether the command went: never run again without a tap.
                unknown ->
                    back("The command may have gone to ${p.agentName}. Check the chat before running it again.", tap = true, maybe = true)
                // The link or the screen went after the "!": the row knows that it is its own, and goes on by itself.
                why == Herdr.BangSend.BANG_LEFT -> back(null, tap = false)
                why == Herdr.BangSend.DRAFT -> back("Waits until ${p.agentName}'s input box is empty.", tap = false)
                why == Herdr.BangSend.NOT_IDLE ->
                    back(if (force) "${p.agentName} is working or asking a question. The command runs when it is ready." else null, tap = false)
                why == null || why == Herdr.BangSend.NOT_CHECKED ->
                    back(if (force) "The app couldn't read ${p.agentName}'s input box, so nothing ran. It tries again by itself." else null, tap = false)
                else -> back(com.billmongan.herdrdroid.questions.bangRefusal(result, why, p.agentName), tap = true)
            }
        }, expectedDraft = composerDraft(p.id), commandOrigin = origin, queuedId = q.id) { t, allowed ->
            started = true
            bangCards.beginRow(q.id)
            why = t.client.submitBangCommand(t.pane, q.text, t.connection, force, ownBang = q.ownBang,
                onBang = { own -> updateQueued(q.id) { it.copy(ownBang = own) } },
                typing = { started = true }, allowed = allowed)
            why == Herdr.BangSend.SENT || why == Herdr.BangSend.UNCONFIRMED
        }
    }

    /**
     * Run on a card whose row [id] failed or may have run (2.2.20). The card has said so, so the tap is the answer: the row
     * goes back to waiting, and is tried at once when it is its pane's next one. Not typed into a running turn.
     */
    internal fun runRowAgain(id: Long) {
        val item = queuedById(id)?.takeIf { !it.inFlight() && it.serverId == current?.id } ?: return
        updateQueued(id) { it.copy(mayHaveSent = false, needsTap = false, note = null, askedAt = android.os.SystemClock.elapsedRealtime(), tries = 0) }
        val next = queued.first { it.serverId == item.serverId && it.paneId == item.paneId }.id == id && !settling(item.paneId) && !menuAhead(item.paneId, id)
        if (next && !linkDown) pane(item.paneId)?.let { runQueuedCommand(item, it) }
    }

    private fun routeQueuedNow(item: QueuedPrompt, target: Pane, screen: String) {
        if (item.command) {
            updateQueued(item.id) { it.copy(askedAt = android.os.SystemClock.elapsedRealtime(), tries = 0) }
            return runQueuedCommand(item, target, force = true)
        }
        val route = com.billmongan.herdrdroid.herdr.sendNowRoute(target.agent, queueStatus(target), screen,
            codexSteeringProven = codexSteeringIsCurrent(target))
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${target.id}: send now, route ${route.name.lowercase()}")
        when (route) {
            com.billmongan.herdrdroid.herdr.SendNowRoute.NORMAL -> dispatchQueued(item, target)
            com.billmongan.herdrdroid.herdr.SendNowRoute.FORCE_CONFIRM -> {
                if (target.agent == "codex") {
                    sendNowConfirmConnection = herdr?.connectionIdentity
                    sendNowConfirm = item.copy(occupant = target)
                } else sendNowConfirm = item
            }
            com.billmongan.herdrdroid.herdr.SendNowRoute.WAIT_FOR_IDLE -> if (backgroundSupport(target.agent, target.agentName) == null) {
                // 2.2.8: Grok and Agy: move the running command to the background, then send once idle.
                backgroundThenSendWhenIdle(item, target)
            } else {
                sayOnRow(item.id, com.billmongan.herdrdroid.herdr.sendNowWaitText(target.agentName))
            }
        }
    }

    /** Send anyway, from the Force Send confirmation: typed in while Claude works, taken after its current step. */
    fun confirmSendNow() {
        val confirmed = sendNowConfirm
        val connection = sendNowConfirmConnection
        val item = confirmed?.let { queuedById(it.id) }
        cancelSendNow()
        if (item == null || item.inFlight() || item.serverId != current?.id) return
        val target = pane(item.paneId) ?: return sayOnRow(item.id, PANE_NOT_LISTED)
        if (waitsForLink(item.id)) return
        if (hasPendingQuestion(target)) { sayOnRow(item.id, "Answer the pending question before sending."); return }
        val confirmedPane = confirmed?.occupant
        if (confirmedPane?.agent == "codex") {
            if (connection == null) return sayOnRow(item.id, "Not sent: not connected.")
            if (confirmedPane.otherHarness(target)) return agentGone(item)
            steerQueuedCodex(item, target)
        } else dispatchQueued(item, target)
    }

    private fun steerQueuedCodex(item: QueuedPrompt, target: Pane) {
        val h = herdr ?: return
        val connection = h.connectionIdentity ?: return
        val server = current?.id ?: return
        if (occupantChanged(item, target)) return
        fun refused(why: String) {
            updateQueued(item.id) { it.copy(sending = false, leaving = false, note = "Not sent: $why. Still queued.") }
        }
        if (h.backend != Backend.TUI || !com.billmongan.herdrdroid.herdr.codexSteeringText(item.text)) {
            refused("Codex steering requires a short chat message and a live composer")
            return
        }
        val token = System.nanoTime()
        updateQueued(item.id) {
            it.copy(sending = true, leaving = true, sendToken = token, sendingSince = System.currentTimeMillis(), needsTap = true, note = null)
        }
        fun ownsRow() = queuedById(item.id)?.sendToken == token
        fun allowed() = ownsRow() && !locked && foreground && current?.id == server && herdr === h &&
            h.connectionIdentity === connection && link == Link.CONNECTED && screen == Screen.Agent(target.id)
        viewModelScope.launch {
            var verifiedViewport: String? = null
            var occupant: String? = null
            val port = object : LocalPromptSend.Port {
                override suspend fun pane(id: String): Pane? {
                    val read = h.cardPaneGuarded(id, connection) ?: return null
                    if (occupant != null && occupant != read.second) return null
                    occupant = read.second
                    return read.first
                }
                override suspend fun viewport(id: String) = h.readStyledViewport(id, connection)
                override fun blocked(fresh: Pane, viewport: String): Boolean {
                    if (fresh.status != Status.WORKING || blocksNormalSend(fresh, viewport) ||
                        holdReason(fresh.id, viewport.trimEnd()) != null ||
                        !com.billmongan.herdrdroid.herdr.codexSteeringReady(viewport)) return true
                    verifiedViewport = viewport
                    return false
                }
                override suspend fun send(fresh: Pane, text: String, permit: WritePermit) {
                    if (fresh.status != Status.WORKING || !allowed()) throw CardCheckFailed()
                    val guard = CardGuard(
                        checkNotNull(occupant), com.billmongan.herdrdroid.herdr.codexSteeringGuard(checkNotNull(verifiedViewport))
                            ?: throw CardCheckFailed(),
                    )
                    h.sendCardInput(fresh.id, CardInput.Submit(text), guard,
                        connection, permit, shellOnly = server in noPython3)
                }
            }
            val result = localPromptSend.send(server, Occupant.of(target),
                item.text, ::allowed, port, allowWorking = true)
            (result.failure as? LinkDown)?.let { if (herdr === h) linkLost(it) }
            if (!ownsRow()) return@launch
            when (result.outcome) {
                LocalPromptSend.Outcome.SENT -> leaveQueue(item.id)
                LocalPromptSend.Outcome.UNCERTAIN -> updateQueued(item.id) {
                    it.copy(sending = false, leaving = false, mayHaveSent = true, note = "Delivery unconfirmed. Check Codex before sending again.")
                }
                else -> refused("the live Codex composer or its occupant could not be verified")
            }
        }
    }

    private var sendNowConfirmConnection: Any? = null

    fun cancelSendNow() {
        sendNowConfirm = null
        sendNowConfirmConnection = null
    }

    /** 2.2.7 (pre-review L3): the queued message that may already have reached the agent, waiting on "Send it again?". */
    var resendConfirm by mutableStateOf<QueuedPrompt?>(null)
        private set

    private fun askQueuedResend(item: QueuedPrompt) {
        pendingResend = null
        resendConfirm = item
    }

    /** "Send again" on that question: Send now, once more, with every guard. */
    fun confirmResend() {
        pendingResend?.let {
            pendingResend = null
            resendPending(it)
            return
        }
        val item = resendConfirm?.let { queuedById(it.id) } ?: run { resendConfirm = null; return }
        sendQueuedNow(item)
    }

    fun cancelResend() { resendConfirm = null; pendingResend = null }

    /** Sends [item] once through [sendMessage] with all its guards; it leaves the queue only when delivered. */
    private fun dispatchQueued(item: QueuedPrompt, target: Pane, token: Long? = null, then: (() -> Unit)? = null) {
        // Pre-review M1 and M2: only a row still queued (not removed meanwhile), and, inside a Send
        // now attempt, only that attempt's own row (a replay or a second tap never sends it again).
        val now = queuedById(item.id) ?: return
        if (token != null && now.sendToken != token) return
        if (occupantChanged(now, target)) return
        updateQueued(item.id) { it.copy(sending = true, leaving = true, sendingSince = System.currentTimeMillis(), needsTap = false, note = null) }
        sendMessage(target, item.text, bound = item.bound(),
            delivered = {
                leaveQueue(item.id)
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${target.id}: send now delivered; removed from the queue")
                then?.invoke()
            },
            failed = { why, started ->
                updateQueued(item.id) {
                    // Pre-review L10: a refused write is said as it is, not as a dropped link.
                    it.copy(sending = false, leaving = false, mayHaveSent = it.mayHaveSent || started, needsTap = true,
                        note = if (started) "It may have reached the agent ($why). Check the agent before sending it again."
                        else "Not sent: $why. Still queued.")
                }
            })
    }

    /**
     * 2.2.8: Send immediately on a queued message for an agent that takes no input while it works but
     * can move its running command to the background (Grok, Agy): [runBackgrounder] until the agent is
     * idle, then the message goes once with every guard. It stays queued if the move can't be shown.
     */
    private fun backgroundThenSendWhenIdle(item: QueuedPrompt, target: Pane) {
        val client = herdr ?: return
        val server = current?.id
        val token = System.nanoTime()
        updateQueued(item.id) { it.copy(sending = true, sendingSince = System.currentTimeMillis(), sendToken = token, note = "Moving the running task to the background…") }
        viewModelScope.launch {
            val outcome = runBackgrounder(client, server, target, pushLimits) { s -> !com.billmongan.herdrdroid.herdr.agentWorking(pane(target.id)?.status ?: Status.UNKNOWN, s) }
            val now = queuedById(item.id)?.takeIf { it.sending && it.sendToken == token } ?: return@launch
            if (outcome == Backgrounder.Outcome.DONE) {
                val p = pane(target.id)?.takeIf { sameKeyOccupant(target, it) }
                if (p != null && current?.id == server) { dispatchQueued(now, p, token); return@launch }
            }
            val why = com.billmongan.herdrdroid.herdr.backgroundOutcomeText(outcome, target.agentName)?.replace("The message is still in its queue.", "")?.trim()
                ?: if (pane(target.id) == null) "that pane isn't open on the computer just now." else "another agent is in the pane now."
            updateQueued(item.id) { if (it.sendToken == token) it.copy(sending = false, sendToken = 0L, note = "Not sent: $why Still queued.") else it }
        }
    }

    /** How often, and how many times, the screen is read after the key to report what it shows (2.2.13). */
    internal var backgroundCheckMs = 700L
    private val BACKGROUND_CHECKS = 4

    // -- Send immediately on a message in the agent's own queue (2.2.8) ----------------------------

    /** The pending sends the chat shows greyed (in the agent's own queue), oldest first. */
    fun pendingSendsShown(paneId: String): List<PendingSend> {
        val shown = pendingFor(paneId).toSet()
        return pendingSends.filter { it.isFor(current?.id, paneId) && !it.removable && (it.text to it.at) in shown }
    }

    /** Pending sends (by id) whose Send immediately is running. */
    var pushingSends by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** Why Send immediately is off for [paneId]'s greyed messages now, or null when it can run. */
    fun sendImmediatelyBlock(paneId: String): String? {
        val p = pane(paneId) ?: return "That pane isn't open on the computer just now."
        // 2.2.17: Claude never presses Ctrl+B here ([backgroundSupport] says so), but its own
        // Ctrl+Enter send-now takes queued messages at once. 2.2.18 (Bill, 2026-12-15: "Yes, send
        // it now"): also while Claude runs a task, from the screen the chat reads ([claudeSendNowOffer]),
        // and when it is off the reason is Claude's own, not the Background button's.
        if (p.agent.equals("claude", true)) {
            if (link != Link.CONNECTED || herdr == null) return "Not connected."
            if (hasPendingQuestion(p)) return "Answer ${p.agentName}'s question first."
            return (claudeSendNowOffer(paneId) as? ClaudeOffer.Refused)?.let { "Not now: ${it.why}." }
        }
        backgroundSupport(p.agent, p.agentName)?.let { return it }
        if (link != Link.CONNECTED || herdr == null) return "Not connected."
        if (hasPendingQuestion(p)) return "Answer ${p.agentName}'s question first."
        return null
    }

    /**
     * Send immediately on a greyed message (2.2.8): it is already typed into the agent's own queue,
     * which the agent reads when its current step ends. A command running in the foreground holds
     * that step, so each time the screen shows one ([foregroundHint]) Ctrl+B moves it to the
     * background, until the message shows in the agent's log or the agent is idle. Never while a
     * question, approval or panel is open; never Esc or Ctrl+C. Bounded by [Backgrounder.Limits].
     */
    fun sendPendingImmediately(text: String, at: Long) {
        val ps = pendingSendsShown((screen as? Screen.Agent)?.paneId ?: return).firstOrNull { it.text == text && it.at == at } ?: return
        // A new tap: what the last one said no longer holds.
        pendingSends = pendingSends.map { if (it.id == ps.id) it.copy(said = null) else it }
        val target = pane(ps.paneId) ?: return sayOnRow(ps.id, PANE_NOT_LISTED)
        // For Claude, a fresh read decides, then it asks for confirmation instead of pushing until taken (2.2.19).
        if (target.agent.equals("claude", true)) return askClaudeSendNowFresh(ps.paneId, ps)
        sendImmediatelyBlock(ps.paneId)?.let { sayOnRow(ps.id, it); return }
        pushUntilTaken(ps.paneId, ps.text, ps.id)
    }

    // -- Remove on a message in the agent's own queue (2.2.18, card hd2218-remove-queued) ----------------

    /** A Remove confirmation, bound to the server, connection, occupant and the exact queued message it was raised for. */
    internal data class ClaudeRemoveAsk(val paneId: String, val serverId: String?, val connection: Any, val occupant: Pane,
                                        val text: String, val pendingId: Long, val identity: String)

    /** The open Remove (from the agent's queue) confirmation, or null. */
    internal var claudeRemoveAsk by mutableStateOf<ClaudeRemoveAsk?>(null)
        private set

    fun claudeRemoveAskedFor(paneId: String): Boolean = claudeRemoveAsk?.let { it.paneId == paneId && it.serverId == current?.id } == true

    fun cancelClaudeRemove() { claudeRemoveAsk = null }

    /** Why Remove is off for [paneId]'s greyed messages now, or null when a tap may check the screen and ask. */
    fun removePendingOff(paneId: String): String? {
        val p = pane(paneId) ?: return "That pane isn't open on the computer just now."
        com.billmongan.herdrdroid.herdr.removeQueuedInAgentOff(p.agent, p.agentName)?.let { return "$it." }
        if (link != Link.CONNECTED || herdr == null) return "Not connected."
        if (hasPendingQuestion(p)) return "Answer ${p.agentName}'s question first."
        return null
    }

    private fun claudeRemoveOfferOn(p: Pane, screen: String, text: String) = com.billmongan.herdrdroid.herdr.claudeRemoveOffer(
        screen, text, holdReason(p.id, screen),
        hasPendingQuestion(p) || checkedSendBlocked(p, screen, null) || usageDialogShown(p.agent, screen),
    )

    /**
     * Remove on a greyed message (2.2.18): reads the pane fresh and, when Claude shows exactly this message as its
     * only queued one, asks to confirm ([claudeRemoveAsk]). No key goes before the confirmation.
     */
    fun removePendingInAgent(text: String, at: Long) {
        val paneId = (screen as? Screen.Agent)?.paneId ?: return
        val ps = pendingSendsShown(paneId).firstOrNull { it.text == text && it.at == at } ?: return
        removePendingOff(paneId)?.let { flash(it); return }
        val p = pane(paneId) ?: return
        val client = herdr ?: return
        val server = current?.id
        viewModelScope.launch {
            val connection = client.connectionIdentity ?: return@launch flash("Not removed: not connected.")
            val s = quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }?.takeIf { it.isNotBlank() }
                ?: return@launch flash("Not removed: ${p.agentName}'s screen couldn't be read.")
            if (current?.id != server || herdr !== client) return@launch
            when (val o = claudeRemoveOfferOn(p, s, ps.text)) {
                is com.billmongan.herdrdroid.herdr.ClaudeRemoveOffer.Refused -> flash("Not removed: ${o.why}.")
                is com.billmongan.herdrdroid.herdr.ClaudeRemoveOffer.Ready ->
                    claudeRemoveAsk = ClaudeRemoveAsk(paneId, server, connection, p, ps.text, ps.id, o.identity)
            }
        }
    }

    /**
     * Remove, from its confirmation: Claude's Up (behind the computer's check that the same single message is queued
     * and the box is empty), then, only when a fresh read shows the box holding that message alone, Clear draft's
     * checked Backspaces. Never Enter, Esc or Ctrl+C. The greyed message leaves the chat only once the box reads empty.
     */
    fun confirmClaudeRemove(paneId: String) {
        val ask = claudeRemoveAsk?.takeIf { it.paneId == paneId } ?: return
        claudeRemoveAsk = null
        val client = herdr ?: return
        if (ask.serverId != current?.id || client.connectionIdentity !== ask.connection)
            return flash("Not removed: the connection changed since you were asked. Nothing was typed.")
        if (paneId in backgroundingPanes) return flash("Not removed: another key action on this pane is still running. Nothing was typed.")
        val server = ask.serverId ?: return
        val connection = ask.connection
        val name = ask.occupant.agentName
        backgroundingPanes = backgroundingPanes + paneId
        viewModelScope.launch {
            try {
                fun same() = !locked && foreground && herdr === client && client.connectionIdentity === connection &&
                    current?.id == server && link == Link.CONNECTED
                val bound = when (val b = bindKeyOn(client, connection, paneId, ask.occupant)) {
                    is KeyBind.Bound -> b
                    else -> return@launch refusedKey(paneId, ask.occupant, b, server, retry = null)
                }
                suspend fun read() = quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }?.takeIf { it.isNotBlank() }
                val lane = server to paneId
                val release = paneDispatch.tryAcquire(lane)
                    ?: return@launch flash("Not removed: another action on this pane is still running. Nothing was typed.")
                try {
                    if (!same()) return@launch flash("Not removed: the view changed. Nothing was typed.")
                    val before = read() ?: return@launch flash("Not removed: $name's screen couldn't be read. Nothing was typed.")
                    val o = claudeRemoveOfferOn(bound.pane, before, ask.text)
                    if (o !is com.billmongan.herdrdroid.herdr.ClaudeRemoveOffer.Ready || o.identity != ask.identity || !sameKeyOccupant(ask.occupant, bound.pane))
                        return@launch flash("Not removed: $name's queue changed since you were asked. Nothing was typed.")
                    val went = try {
                        client.withKeyRebind(paneId, connection, bound) { d ->
                            val permit = writeGate.open(lane, WritePermit(::same)) ?: return@launch flash("Not removed: this pane is closing.")
                            try {
                                client.sendBackgroundKey(paneId, com.billmongan.herdrdroid.herdr.BackgroundStep.CLAUDE_QUEUED_EDIT, before, d,
                                    connection, permit, key = "up", composerRegion = o.composerRegion)
                            } finally { writeGate.finish(lane, permit) }
                        }
                    } catch (e: KeyRebindRefused) {
                        return@launch flash(e.refused.why)
                    } catch (e: com.billmongan.herdrdroid.herdr.OccupantChanged) {
                        return@launch flash("Not removed: the pane occupant changed. No key went to its new occupant.")
                    } catch (e: DeliveryUncertain) {
                        return@launch flash("Up may have reached $name. Nothing else was typed; check the pane.")
                    } catch (e: CardCheckFailed) {
                        return@launch flash("Not removed: the check on the computer failed. Nothing was typed.")
                    }
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: Up to edit Claude's queue ${if (went) "went" else "refused by the check"}")
                    if (!went) return@launch flash("Not removed: $name's screen changed (its queue, a task, text in the input box, or a dialog). Nothing was typed.")
                } finally {
                    release()
                }
                // Up went: the box must now hold this message alone before anything is deleted.
                var box: String? = null
                for (i in 0 until BACKGROUND_CHECKS) {
                    delay(backgroundCheckMs)
                    if (!same()) break
                    val now = read() ?: continue
                    box = com.billmongan.herdrdroid.herdr.paneDraftOf(now, ask.occupant.agent)?.text
                    if (box != null) break
                }
                val pulled = box
                if (!same()) return@launch flash("Up went to $name, but the view changed before the input box was checked. Nothing else was typed; check the original pane.")
                if (pulled == null || !com.billmongan.herdrdroid.herdr.claudeQueuedIs(pulled, ask.text))
                    return@launch flash("Up went, but $name's input box doesn't show only this message. Nothing else was typed; check the pane.")
                val target = cardTarget(paneId)?.takeIf {
                    same() && it.server == server && it.client === client && it.connection === connection && sameKeyOccupant(ask.occupant, it.pane)
                } ?: return@launch flash("Up went to $name, but the view changed before the input box could be cleared. Nothing else was typed; check the original pane.")
                clearPaneDraftImpl(PaneDraftShown(target, pulled, actionable = true, clearable = true)) {
                    pendingSends = pendingSends.filterNot { it.id == ask.pendingId }
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: removed a message from Claude's queue")
                    flash("Removed from $name's queue. $name never received it.")
                }
            } finally {
                backgroundingPanes = backgroundingPanes - paneId
            }
        }
    }

    internal var pushLimits = Backgrounder.Limits()

    private fun pushUntilTaken(paneId: String, text: String, knownId: Long? = null) {
        val target = pane(paneId) ?: return
        if (backgroundSupport(target.agent, target.agentName) != null) return
        val client = herdr ?: return
        val server = current?.id
        fun pendingId(): Long? = knownId?.takeIf { id -> pendingSends.any { it.id == id } }
            ?: pendingSends.lastOrNull { it.isFor(server, paneId) && !it.removable && it.text == text }?.id
        val id = pendingId() ?: return
        if (id in pushingSends) return
        pushingSends = pushingSends + id
        viewModelScope.launch {
            val outcome = try {
                runBackgrounder(client, server, target, pushLimits) { pendingSends.none { it.id == id } || !com.billmongan.herdrdroid.herdr.agentWorking(pane(paneId)?.status ?: Status.UNKNOWN, it) }
            } finally {
                pushingSends = pushingSends - id
            }
            com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: send immediately ${outcome.name.lowercase()}")
            com.billmongan.herdrdroid.herdr.backgroundOutcomeText(outcome, target.agentName)?.let { sayOnRow(id, it, server, paneId) }
            if (current?.id == server) readPane(paneId)
        }
    }

    /** 2.2.15: [bindKey] on [client], with a fresh pane-list read to tell a gone pane from an unreadable one. */
    private suspend fun bindKeyOn(client: Herdr, connection: Any, paneId: String, expect: Pane) = quietly { h ->
        if (h === client) h.bindKey(paneId, connection, expect, listed = { quietly { c -> if (c === client) c.panesOn(connection).any { it.id == paneId } else null } }) else null
    } ?: KeyBind.Refused(com.billmongan.herdrdroid.herdr.KEY_UNREAD)

    private fun refusedKey(paneId: String, p: Pane, b: KeyBind, server: String?, retry: (() -> Unit)?, say: Boolean = true,
                           tell: (String) -> Unit = ::flash) {
        val r = b as? KeyBind.Refused ?: return
        if (say) tell(r.why)
        com.billmongan.herdrdroid.herdr.offerKeyRefusal(paneId, p.agentName, r, on(server), retry)
    }

    /**
     * 2.2.8: a [Backgrounder] run on [target] until [done]. Every read is
     * fresh and checked here (the occupant, a question, a panel, the server and the link); every key
     * goes through [Herdr.sendBackgroundKey], bound to the occupant digest read at the start, so the
     * computer types it only while its own read still shows the step's hint and no dialog.
     */
    private suspend fun runBackgrounder(
        client: Herdr, server: String?, target: Pane, limits: Backgrounder.Limits,
        onPressed: (com.billmongan.herdrdroid.herdr.BackgroundStep) -> Unit = {},
        permitted: () -> Boolean = { true },
        done: (String) -> Boolean,
    ): Backgrounder.Outcome {
        val paneId = target.id
        val lane = (server ?: return Backgrounder.Outcome.UNREADABLE) to paneId
        val connection = client.connectionIdentity ?: return Backgrounder.Outcome.UNREADABLE
        fun same() = permitted() && !locked && foreground && herdr === client && client.connectionIdentity === connection &&
            current?.id == server && link == Link.CONNECTED
        if (!same()) return Backgrounder.Outcome.TARGET_CHANGED
        val bound = when (val b = bindKeyOn(client, connection, paneId, target)) {
            is KeyBind.Bound -> b
            else -> return com.billmongan.herdrdroid.herdr.keyBindOutcome(b).also { refusedKey(paneId, target, b, server, null, say = false) }
        }
        val port = object : Backgrounder.Port {
            override suspend fun screen(): String? =
                if (!same()) null else quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }?.takeIf { it.isNotBlank() }
            override fun blocked(screen: String): Boolean {
                // Review r1: a lagging list is not the judge; the pane bound by fresh reads stands in (the computer re-checks it).
                val p = pane(paneId)?.takeIf { sameKeyOccupant(target, it) } ?: bound.pane
                return !same() || hasPendingQuestion(p) || checkedSendBlocked(p, screen, null) || usageDialogShown(p.agent, screen)
            }
            override fun done(screen: String) = done(screen)
            override suspend fun press(step: com.billmongan.herdrdroid.herdr.BackgroundStep, viewport: String): Boolean {
                val release = paneDispatch.tryAcquire(lane) ?: throw CardCheckFailed()
                try {
                    if (!canPoll || blocked(viewport)) return false
                    val went = client.withKeyRebind(paneId, connection, bound) { d ->
                        val permit = writeGate.open(lane, WritePermit(::same)) ?: throw CardCheckFailed()
                        try { client.sendBackgroundKey(paneId, step, viewport, d, connection, permit) } finally { writeGate.finish(lane, permit) }
                    }
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: Ctrl+B for ${step.check} ${if (went) "went" else "refused by the check"}")
                    if (went) onPressed(step)
                    return went
                } finally {
                    release()
                }
            }
            override suspend fun pause(ms: Long) = delay(ms)
        }
        return try {
            Backgrounder(target.agent, port, limits).run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: KeyRebindRefused) {
            com.billmongan.herdrdroid.herdr.keyBindOutcome(e.refused)
        } catch (e: com.billmongan.herdrdroid.herdr.OccupantChanged) {
            Backgrounder.Outcome.TARGET_CHANGED
        } catch (e: DeliveryUncertain) {
            Backgrounder.Outcome.UNCERTAIN
        } catch (e: CardCheckFailed) {
            Backgrounder.Outcome.CHECK_FAILED
        } catch (e: LinkDown) {
            if (herdr === client) linkLost(e)
            Backgrounder.Outcome.UNREADABLE
        } catch (e: Exception) {
            Backgrounder.Outcome.UNREADABLE
        }
    }

    // -- Foreground and background on the Running under page (2.2.8) ----------------------------

    /** The pane's latest screen read for the Running under page, by pane id. */
    var workScreens by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** Pids the Background button just moved, and when, until a read confirms or a timeout. */
    var movedToBackground by mutableStateOf<Map<String, Pair<Set<Int>, Long>>>(emptyMap())
        private set

    /** Reads the pane's screen for the page's Foreground and Background marks (Claude Code only). */
    suspend fun refreshWorkScreen(paneId: String) {
        val p = pane(paneId) ?: return
        if (p.isProbe || !p.agent.equals("claude", true)) return
        val client = herdr ?: return
        val connection = client.connectionIdentity
        val server = current?.id
        val s = quietly { h -> h.readStyled(paneId, sendReadLines(p.agent)) }?.takeIf { it.isNotBlank() }
        if (herdr !== client || client.connectionIdentity !== connection || current?.id != server ||
            pane(paneId)?.sameWorkIdentity(p) != true) return
        workScreens = if (s == null) workScreens - paneId else workScreens + (paneId to s)
        // A read with no foreground command confirms the move. The prediction expires even if the read fails.
        movedToBackground[paneId]?.let { (_, at) ->
            if (System.currentTimeMillis() - at > 10_000 ||
                (s != null && !com.billmongan.herdrdroid.herdr.claudeBackgroundHint(s)))
                movedToBackground = movedToBackground - paneId
        }
    }

    /** Where each shell under [paneId] runs, with the Background button's move shown at once. */
    internal fun shellPlaces(paneId: String): Map<Int, com.billmongan.herdrdroid.herdr.RunPlace> {
        val p = pane(paneId)
        val procs = work[paneId]?.activeProcs(p?.agent).orEmpty()
        return com.billmongan.herdrdroid.herdr.shellPlaces(p?.agent, workScreens[paneId], procs, movedToBackground[paneId]?.first.orEmpty())
    }

    /**
     * 2.2.13 (Bill, 2026-12-01): the foreground commands Claude's latest screen shows that no listed shell runs (the
     * process read lags the screen, or its command was cut or masked differently), so the page lists them from the screen.
     */
    internal fun screenOnlyForeground(paneId: String): List<com.billmongan.herdrdroid.herdr.ScreenCommand> {
        val p = pane(paneId)
        return com.billmongan.herdrdroid.herdr.screenOnlyForegroundCommands(p?.agent, workScreens[paneId], work[paneId]?.activeProcs(p?.agent).orEmpty())
    }

    /** The page's Background buttons in flight, by pane. */
    var backgroundingPanes by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * The page's Background button (2.2.8; Muse's review: never a blind Ctrl+B). Only for agents whose
     * move the screen shows ([backgroundSupport]); others say why and type nothing. Each key goes
     * through [runBackgrounder] (fresh reads, the computer's own check of the occupant and the screen
     * right before it). A shell the screen showed for certain in the foreground is marked Background
     * at once, and the next reads confirm it.
     */
    fun backgroundForeground(paneId: String) = backgroundForeground(paneId) { true }

    internal fun backgroundTerminalTask(paneId: String, frame: TerminalFrame?) {
        if (frame == null || frame.live.id != paneId || !terminalBackgroundFrameMatches(paneId, frame, frame.source.client)) {
            flash("Wait for a verified read of this pane before moving its task.")
            return
        }
        // 2.2.17 (Bill, 2026-12-10: Ctrl+B from the subshell screen "says the screen changed"): a key Bill
        // asks for on the terminal screen he is looking at is a raw terminal key, like the keypad's Ctrl+B:
        // the verified frame and occupant checks above and in sendTerminalKeys, never the chat page's guarded
        // task move (claudeTaskKey / BACKGROUND_CHECK), whose one-running-task, empty-box and no-panel rules a
        // subshell or background-shell screen can never pass. The key goes through the painted frame (the
        // screen being shown), so a shell whose output, timer, cwd or session moved since the frame was read
        // still gets it (2.2.16), while a replaced agent, a closed pane or a stale scan epoch refuses above.
        val shown = paintedTerminal?.takeIf { it.live.id == paneId } ?: frame
        sendTerminalKeys(paneId, shown, com.billmongan.herdrdroid.herdr.Backgrounding.KEY)
    }

    /**
     * Review round 2 (codex): Background from a row that names one command (a "Shown on screen" row or a Foreground
     * shell's dialog). [task] is that command's task identity on the screen the row was drawn from
     * ([com.billmongan.herdrdroid.herdr.claudeTaskForCommand]), [occupant] the pane as it was then. The key goes only
     * while a fresh read shows that same task and occupant; a finished A replaced by B gets no key.
     */
    fun backgroundCommand(paneId: String, occupant: Pane, task: String) {
        if (occupant.id != paneId) return flash(PANE_NOT_LISTED)
        if (!occupant.agent.equals("claude", true)) return
        // 2.2.15: the list is not the judge (a missing or other-agent row there was refused at once); the key's fresh reads are.
        if (pane(paneId)?.let(::hasPendingQuestion) == true) return flash("Not sent: ${occupant.agentName} has a question open. Answer it first.")
        claudeTaskKey(paneId, com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_B, { true }, expectTask = task, expect = occupant)
    }

    /** The task identity and occupant a row for [command] is bound to, from the latest screen; null when not exactly one. */
    internal fun commandTarget(paneId: String, command: String): Pair<Pane, String>? {
        val p = pane(paneId) ?: return null
        val screen = workScreens[paneId] ?: return null
        return com.billmongan.herdrdroid.herdr.claudeTaskForCommand(screen, command)?.let { p to it }
    }

    /** The latest screen read for the Running under page, or null. */
    internal fun workScreen(paneId: String): String? = workScreens[paneId]

    /** The command Claude's wrapper shell runs for [pid] (the process itself, or the wrapper above it), or null. */
    internal fun shellCommandOf(paneId: String, pid: Int): String? {
        val procs = work[paneId]?.procs.orEmpty().associateBy { it.pid }
        var at = procs[pid]
        var guard = 0
        while (at != null && at.shell == null && guard++ < 16) at = procs[at.ppid]
        return at?.shell
    }

    /** Whether Background and Ctrl+Enter are offered for Claude's pane now, from the latest page read (2.2.13). */
    internal fun claudeKeyOffer(paneId: String): ClaudeOffer {
        val p = pane(paneId) ?: return ClaudeOffer.Refused("that pane isn't open on the computer just now")
        val screen = workScreens[paneId]?.takeIf { it.isNotBlank() }
            ?: return ClaudeOffer.Refused("Claude's screen hasn't been read yet")
        return claudeOfferOn(p, screen)
    }

    private fun claudeOfferOn(p: Pane, screen: String) = com.billmongan.herdrdroid.herdr.claudeKeyOffer(
        screen, holdReason(p.id, screen),
        hasPendingQuestion(p) || checkedSendBlocked(p, screen, null) || usageDialogShown(p.agent, screen),
    )

    /**
     * The screen Send now (Ctrl+Enter) is judged on (2.2.18): the latest styled read ([workScreens], which the Chat
     * page now refreshes too), else the chat's own fresh read of this pane. Before, Chat never refreshed
     * [workScreens], so Send immediately stayed greyed there.
     */
    private fun claudeSendNowScreen(paneId: String): String? =
        workScreens[paneId]?.takeIf { it.isNotBlank() }
            ?: paneText.takeIf { paneTextPane == paneId && paneReadProblem == null && it.isNotBlank() }

    /** 2.2.18: Send immediately is hidden on [paneId] (Claude's queued row names a send-now key the app doesn't know). */
    fun sendImmediatelyHidden(paneId: String): Boolean =
        pane(paneId)?.agent.equals("claude", true) && (claudeSendNowOffer(paneId) as? ClaudeOffer.Refused)?.hide == true

    /** Whether Send now (Claude's own send-now key) is offered for [paneId]'s queued messages now (2.2.18: running tasks allowed). */
    internal fun claudeSendNowOffer(paneId: String): ClaudeOffer {
        val p = pane(paneId) ?: return ClaudeOffer.Refused("that pane isn't open on the computer just now")
        val screen = claudeSendNowScreen(paneId) ?: return ClaudeOffer.Refused("Claude's screen hasn't been read yet")
        return claudeSendNowOfferOn(p, screen)
    }

    /**
     * 2.2.19: [fresh] means [screen] was read just now, so the screen alone decides a question: a blocked status that
     * the screen does not back (no question, dialog or panel on it) is stale and does not hold Send immediately.
     */
    private fun claudeSendNowOfferOn(p: Pane, screen: String, fresh: Boolean = false): ClaudeOffer =
        com.billmongan.herdrdroid.herdr.claudeSendNowOffer(screen, holdReason(p.id, screen), claudeDialogOn(p, screen, fresh))

    /** A question, approval or panel on [screen]; when [fresh], a blocked status the screen does not back is ignored. */
    private fun claudeDialogOn(p: Pane, screen: String, fresh: Boolean): Boolean {
        val judged = if (fresh && p.status == Status.NEEDS_YOU) p.copy(status = Status.WORKING) else p
        return (!fresh && hasPendingQuestion(p)) || checkedSendBlocked(judged, screen, null) || usageDialogShown(p.agent, screen)
    }

    fun ctrlEnterForeground(paneId: String) = ctrlEnterForeground(paneId) { true }

    internal fun ctrlEnterForeground(paneId: String, permitted: () -> Boolean) {
        val p = pane(paneId) ?: return flash(PANE_NOT_LISTED)
        if (!p.agent.equals("claude", true)) return
        claudeTaskKey(paneId, com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_ENTER, permitted)
    }

    /**
     * 2.2.13 (Bill, 2026-12-01: "force send"): a Send now (interrupt) confirmation, bound to what raised it (review
     * round 2): the server, the connection, the pane's occupant and the exact queued messages ([queue], as
     * [com.billmongan.herdrdroid.herdr.claudeQueuedIdentity] names them). Confirm sends only while all of those are the
     * same on a fresh read; a finished turn with a new queue, a restarted Claude or another server refuses.
     */
    internal data class ClaudeSendNowAsk(val paneId: String, val serverId: String?, val connection: Any?, val occupant: Pane, val queue: String,
                                          /** 2.2.18: the send-now key the screen named, and how many messages it held, for the dialog. */
                                          val key: com.billmongan.herdrdroid.herdr.ClaudeTaskKey = com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_ENTER,
                                          val count: Int = 1)

    /** The open Send now (interrupt) confirmation, or null. */
    internal var claudeSendNowAsk by mutableStateOf<ClaudeSendNowAsk?>(null)
        private set

    /** True when the open confirmation belongs to [paneId] on this server. */
    fun claudeSendNowAskedFor(paneId: String): Boolean = claudeSendNowAsk?.let { it.paneId == paneId && it.serverId == current?.id } == true

    /** Send now (interrupt), from its confirmation: Claude's own Ctrl+Enter, behind the same checks, one key. */
    fun confirmClaudeSendNow(paneId: String) {
        val ask = claudeSendNowAsk?.takeIf { it.paneId == paneId } ?: return
        claudeSendNowAsk = null
        if (ask.serverId != current?.id || ask.connection == null || herdr?.connectionIdentity !== ask.connection)
            return paneFlash(ask.serverId, paneId, "Not sent: the connection changed since you were asked. Nothing was sent.")
        if (!ask.occupant.agent.equals("claude", true)) return
        claudeTaskKey(paneId, com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_ENTER, { true }, queuedOnly = true, ask = ask, expect = ask.occupant)
    }

    fun cancelClaudeSendNow() { claudeSendNowAsk = null }

    /** Asks to confirm Send now (interrupt) for [paneId] (the Running under page's button), bound to the screen shown. */
    fun askClaudeSendNow(paneId: String) = raiseClaudeSendNow(paneId, claudeSendNowScreen(paneId), claudeSendNowOffer(paneId))

    /**
     * 2.2.19 (Bill, 2026-12-17: "Force send immediately is still greyed out please fix in 2.2.19"): Send immediately on a
     * greyed Claude message reads the pane at the tap, so an old or missing screen or a stale blocked status never
     * keeps it off. A refusal says Claude's reason; the message stays in Claude's queue.
     */
    private fun askClaudeSendNowFresh(paneId: String, greyed: PendingSend? = null) {
        val client = herdr
        val connection = client?.connectionIdentity
        val server = current?.id
        // On the greyed message's own row; a message Claude took meanwhile has none, so then in its pane.
        val say = { why: String -> greyed?.let { sayOnRow(it.id, why, server, paneId) } ?: paneFlash(server, paneId, why) }
        if (link != Link.CONNECTED || client == null || connection == null)
            return say("Not connected: not sent. The message stays in Claude's queue.")
        val visit = paneVisit
        viewModelScope.launch {
            val s = quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }?.takeIf { it.isNotBlank() }
                ?: return@launch say("Not sent: Claude's screen couldn't be read. The message stays in its queue.")
            if (current?.id != server || herdr !== client || link != Link.CONNECTED)
                return@launch say("Not connected: not sent. The message stays in Claude's queue.")
            if (locked) return@launch say(LOCKED_KEPT)
            workScreens = workScreens + (paneId to s)
            val p = pane(paneId) ?: return@launch say(PANE_NOT_LISTED)
            // 2.2.19 (Bill, 2026-12-17: "Claude shows no queued message but it won't send my queued message when I do
            // send immediately fix in 2.2.19"): with no queued copy, no draft and no dialog on the fresh screen, the
            // message is not waiting in Claude. It is sent again, unless the log or the screen shows Claude has it.
            if (greyed != null && com.billmongan.herdrdroid.herdr.claudeQueuedMessages(s).isEmpty() &&
                holdReason(p.id, s) == null && !claudeDialogOn(p, s, fresh = true)) return@launch resendGreyed(greyed, paneId, s, client, connection, visit)
            raiseClaudeSendNow(paneId, s, claudeSendNowOfferOn(p, s, fresh = true), say)
        }
    }

    /**
     * Rows (by id) whose text is being written to Claude now (2.2.19). Every write claims its row before its first read
     * and lets go when it ends: a new send ([sendOne]), a replay ([perform]) and a held message's retry ([deliverHeld]).
     */
    private var writing by mutableStateOf<Set<Long>>(emptySet())
    /** Rows (by id) whose text herdr took less than [SENT_AGAIN_MS] ago (2.2.19). */
    private var justSent by mutableStateOf<Set<Long>>(emptySet())
    private val SENT_AGAIN_MS = 60_000L
    private val JUST_SENT = "This message was just sent. Waiting for Claude to show it; you can send it again after a minute."

    private val CHAT_LEFT = "Not sent: the message's chat was closed before Claude's log could be checked. The message stays there."

    /** No tap types row [id] again now; asked in the same step that starts the new send, with nothing read in between. */
    private fun sentOrWriting(id: Long) = id in writing || id in justSent

    /** Herdr took a copy of row [id]: it is not typed again for [SENT_AGAIN_MS]. */
    private fun tookCopy(id: Long) {
        justSent = justSent + id
        viewModelScope.launch { delay(SENT_AGAIN_MS); justSent = justSent - id }
    }

    /** Why Send immediately on a greyed message would not type it again now (2.2.19), or null; never when Claude shows a queue, which its own key sends. */
    fun resendUnderWay(text: String, at: Long): String? = JUST_SENT.takeIf {
        pendingSends.any { it.text == text && it.at == at && sentOrWriting(it.id) && !it.removable &&
            com.billmongan.herdrdroid.herdr.claudeQueuedMessages(claudeSendNowScreen(it.paneId).orEmpty()).isEmpty() }
    }

    /** A message's first row as Claude draws it, for comparing (2.2.19): its first letters and digits, or the row itself when it has none. */
    private fun firstRowKey(t: String): String {
        val row = t.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return norm(row).take(20).ifEmpty { row }
    }

    /**
     * A greyed message Claude's fresh [screen] shows neither queued nor in its box is sent again (2.2.19), once at a
     * time. Only Claude's log clears a row. The screen can't tell this message from an older one with the same text, so
     * with any copy on it, or with a log that can't be read now, the message is neither sent nor dropped. The log can be
     * checked only while the chat of the tap ([visit]) is open, so leaving it stops the send too.
     */
    private suspend fun resendGreyed(greyed: PendingSend, paneId: String, screen: String, client: Herdr, connection: Any, visit: Long) {
        fun say(why: String) = sayOnRow(greyed.id, why, greyed.serverId, paneId)
        // By id, whatever the row looks like now: an idle refresh can mark it undelivered during the reads.
        if (sentOrWriting(greyed.id)) return say(JUST_SENT)
        fun chatOpen() = paneVisit == visit && transcriptPane == paneId && transcriptState == TranscriptMode.ON
        if (!chatOpen()) return say(CHAT_LEFT)
        // Read once more when the open chat's own refresh landed first, which makes this read count for nothing.
        val logRead = readTranscript(paneId) || readTranscript(paneId)
        // The same agent it was typed for, as the computer reports it now; a /clear or another folder is still that agent.
        (greyed.bound?.occupant ?: greyed.recipient)?.let { was ->
            val seen = quietly { h ->
                if (h !== client) null
                else com.billmongan.herdrdroid.herdr.harnessChanged(was) { h.relayPane(paneId, connection) }.orEmpty()
            }
            if (seen == null || seen.isNotEmpty() && seen.all { it == null })
                return say("Not sent: Claude's screen couldn't be read. The message stays in its queue.")
            if (seen.isNotEmpty()) return say("Not sent: the pane has another agent now. The message stays here.")
        }
        val live = pendingSends.firstOrNull { it.id == greyed.id }
            ?: return if (chatOpen()) say("Claude already has this message: it is in Claude's log.") else Unit
        if (!chatOpen()) return say(CHAT_LEFT)
        if (sentOrWriting(live.id)) return say(JUST_SENT)
        if (locked) return say(LOCKED_KEPT)
        if (herdr !== client || link != Link.CONNECTED || !live.isFor(current?.id, paneId))
            return say("Not connected: not sent. The message stays in Claude's queue.")
        val p = pane(paneId) ?: return say(PANE_NOT_LISTED)
        val key = firstRowKey(live.text)
        val shown = com.billmongan.herdrdroid.herdr.stripAnsi(screen).lines().map { it.trimStart() }
            .any { it.startsWith("❯") && firstRowKey(it.removePrefix("❯")) == key }
        if (shown) return say("Claude's screen already shows this text, so it was not sent again. The message stays here until Claude's log has it.")
        if (!logRead) return say("Not sent: Claude's log couldn't be read to check for this message. The message stays here.")
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${p.id}: send immediately found no queued copy; sending it again")
        paneFlash(greyed.serverId, paneId, "Claude showed no queued copy of this message, so it is being sent again.")
        pendingSends = pendingSends.filterNot { it.id == live.id }
        sendOne(p, live.text, bound = untilLocked(BoundSend(p, live.text)))
    }

    private fun raiseClaudeSendNow(paneId: String, screen: String?, offer: ClaudeOffer,
                                   say: (String) -> Unit = { paneFlash(current?.id, paneId, it) }) {
        val p = pane(paneId)
        val queue = screen?.let { com.billmongan.herdrdroid.herdr.claudeQueuedIdentity(it) }
        if (offer is ClaudeOffer.Refused) return say("Not sent: ${offer.why}.")
        if (p == null || screen == null || queue == null || offer !is ClaudeOffer.QueuedOnly)
            return say("Not sent: Claude no longer shows queued messages behind a running turn.")
        claudeSendNowAsk = ClaudeSendNowAsk(paneId, current?.id, herdr?.connectionIdentity, p, queue, offer.sendKey, offer.queued.size)
    }

    /**
     * 2.2.13, best effort and honest: one [key] to Claude, once per tap (2.2.15: retried only when the computer typed nothing). A fresh read just before
     * must offer it ([claudeKeyOffer]: one running task, empty input box, no dialog), the computer repeats
     * those checks and the occupant check right before the key, and the result is never called a move: "Sent
     * Ctrl+B; check the pane", then what later reads show, neutrally. The residual race (Claude's screen
     * changing between the computer's check and the key) is not closed: herdr 0.9.5 has no compare-and-send.
     */
    private fun claudeTaskKey(paneId: String, key: com.billmongan.herdrdroid.herdr.ClaudeTaskKey, permitted: () -> Boolean,
                              queuedOnly: Boolean = false, ask: ClaudeSendNowAsk? = null, expectTask: String? = null, expect: Pane? = null) {
        // 2.2.15: [expect] is the occupant a row or a confirmation was shown for; the fresh reads below decide, not the list.
        val p = expect ?: pane(paneId) ?: return flash(PANE_NOT_LISTED)
        val client = herdr ?: return
        if (paneId in backgroundingPanes) return
        val server = current?.id
        // 2.2.20: what a queued message's Send now comes to is said in its own pane, whichever pane is open by then.
        fun say(why: String, was: Pane? = pane(paneId)) = if (queuedOnly) paneFlash(server, paneId, why, was) else flash(why)
        // 2.2.18: the key that goes; a queued Send now uses the key Claude's screen names on the fresh read.
        var sent = key
        backgroundingPanes = backgroundingPanes + paneId
        viewModelScope.launch {
            try {
                val connection = client.connectionIdentity ?: return@launch say("Not sent: not connected.")
                // Review round 2: a confirmed Send now goes only on the connection and server that raised it.
                if (ask != null && (ask.connection !== connection || ask.serverId != server))
                    return@launch say("Not sent: the connection changed since you were asked. Nothing was sent.")
                fun same() = permitted() && !locked && foreground && herdr === client && client.connectionIdentity === connection &&
                    current?.id == server && link == Link.CONNECTED
                if (!same()) return@launch say("Not sent: the view changed. Try again.")
                // 2.2.15: the same agent in the pane, its folder or session may move; reads retried.
                val bound = when (val b = bindKeyOn(client, connection, paneId, p)) {
                    is KeyBind.Bound -> b
                    else -> return@launch refusedKey(paneId, p, b, server, retry = { claudeTaskKey(paneId, key, permitted, queuedOnly, ask, expectTask, expect) }, tell = { say(it, was = null) })
                }
                suspend fun read() = quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }?.takeIf { it.isNotBlank() }
                val live = bound.pane
                suspend fun evaluateOffer(): Triple<String, com.billmongan.herdrdroid.herdr.BackgroundStep, String>? {
                    val s = read() ?: run { say("Not sent: ${p.agentName}'s screen couldn't be read."); return null }
                    workScreens = workScreens + (paneId to s)
                    // 2.2.18: a confirmed Send now is judged on the queue alone; a running task no longer refuses it.
                    return when (val o = if (queuedOnly) claudeSendNowOfferOn(live, s, fresh = true) else claudeOfferOn(live, s)) {
                        is ClaudeOffer.Refused -> { say("Not sent: ${o.why}."); return null }
                        is ClaudeOffer.Ready -> {
                            // Review round 2 (foreground shell): a row's Background moves only the task that row named.
                            if (expectTask != null && o.task != expectTask) {
                                say("Not sent: Claude now runs a different command than the one you picked. Nothing was sent.")
                                return null
                            }
                            Triple(s, com.billmongan.herdrdroid.herdr.BackgroundStep.CLAUDE, o.composerRegion)
                        }
                        is ClaudeOffer.QueuedOnly -> {
                            // 2.2.13 (Bill, 2026-12-01): nothing to background, but messages are queued: offer the forced send.
                            val queue = com.billmongan.herdrdroid.herdr.claudeQueuedIdentity(s)
                                ?: run { say("Not sent: Claude's queued messages couldn't be read whole."); return null }
                            if (!queuedOnly) {
                                claudeSendNowAsk = ClaudeSendNowAsk(paneId, server, connection, live, queue, o.sendKey, o.queued.size)
                                say("Nothing to move to the background; ${p.agentName} holds ${o.queued.size} queued. Confirm Send now (interrupt) to send them.")
                                return null
                            }
                            // Review round 2: the queue on this fresh read must be the one the confirmation named.
                            if (ask != null && (ask.queue != queue || !sameKeyOccupant(ask.occupant, live))) {
                                say("Not sent: Claude's queued messages changed since you were asked. Nothing was sent.")
                                return null
                            }
                            sent = o.sendKey
                            Triple(s, com.billmongan.herdrdroid.herdr.BackgroundStep.CLAUDE_QUEUED, o.composerRegion)
                        }
                    }
                }
                var evaluated = evaluateOffer() ?: return@launch
                var (before, step, region) = evaluated
                var queuedBefore = com.billmongan.herdrdroid.herdr.claudeQueuedMessages(before).size
                var shellsBefore = com.billmongan.herdrdroid.herdr.claudeBackgroundShellCountShown(before)
                val lane = (server ?: return@launch) to paneId
                // 2.2.13 (Bill: "it shouldn't be rejecting my commands"): another action on this pane first; this one
                // waits its turn (up to 30 s, while the view is the same) instead of being refused.
                var acquired = paneDispatch.tryAcquire(lane)
                var waited = false
                val waitUntil = android.os.SystemClock.elapsedRealtime() + 30_000
                while (acquired == null && same() && android.os.SystemClock.elapsedRealtime() < waitUntil) {
                    waited = true
                    delay(250)
                    acquired = paneDispatch.tryAcquire(lane)
                }
                val release = acquired ?: return@launch say("Not sent: another action on this pane is still running. Check the pane.")
                try {
                    if (!same()) return@launch say("Not sent: the view changed. Try again.")
                    if (waited) {
                        evaluated = evaluateOffer() ?: return@launch
                        before = evaluated.first
                        step = evaluated.second
                        region = evaluated.third
                        queuedBefore = com.billmongan.herdrdroid.herdr.claudeQueuedMessages(before).size
                        shellsBefore = com.billmongan.herdrdroid.herdr.claudeBackgroundShellCountShown(before)
                    }
                    val went = try {
                        client.withKeyRebind(paneId, connection, bound) { d ->
                            val permit = writeGate.open(lane, WritePermit(::same)) ?: return@launch say("Not sent: this pane is closing.")
                            try { client.sendBackgroundKey(paneId, step, before, d, connection, permit, key = sent.key, composerRegion = region) } finally { writeGate.finish(lane, permit) }
                        }
                    } catch (e: KeyRebindRefused) {
                        return@launch say(e.refused.why, was = null)
                    } catch (e: com.billmongan.herdrdroid.herdr.OccupantChanged) {
                        return@launch say("Not sent: the pane occupant changed. No key went to its new occupant.", was = null)
                    } catch (e: DeliveryUncertain) {
                        return@launch say("${sent.label} may have reached ${p.agentName}. No second key was sent; check the pane.")
                    } catch (e: CardCheckFailed) {
                        return@launch say("Not sent: the check on the computer failed.")
                    }
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to $paneId: ${sent.label} for Claude ${if (went) "went" else "refused by the check"}")
                    if (!went) return@launch say(if (queuedOnly) "Not sent: Claude's screen changed (its queued messages, a task, text in the input box, or a dialog)."
                        else "Not sent: Claude's screen changed (a different or second task, text in the input box, or a dialog).")
                } finally {
                    release()
                }
                say(com.billmongan.herdrdroid.herdr.claudeKeySentText(sent))
                // Read-only follow-up: never a second key, never a claim that the task moved.
                fun after(s: String?) = if (queuedOnly) com.billmongan.herdrdroid.herdr.claudeSendNowAfterText(queuedBefore, s?.let { com.billmongan.herdrdroid.herdr.claudeQueuedMessages(it).size })
                    else com.billmongan.herdrdroid.herdr.claudeKeyAfterText(shellsBefore, s?.let { com.billmongan.herdrdroid.herdr.claudeBackgroundShellCountShown(it) })
                var text = after(null)
                for (i in 0 until BACKGROUND_CHECKS) {
                    delay(backgroundCheckMs)
                    val now = read() ?: continue
                    workScreens = workScreens + (paneId to now)
                    text = after(now)
                    if (!text.startsWith("No change")) break
                }
                say(com.billmongan.herdrdroid.herdr.claudeKeySentText(sent) + ". " + text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkDown) {
                if (herdr === client) linkLost(e)
                say("${sent.label} may or may not have been sent: the link dropped. Check the pane.")
            } catch (e: Exception) {
                say("Not sent: ${com.billmongan.herdrdroid.diag.DiagLog.describe(e)}")
            } finally {
                backgroundingPanes = backgroundingPanes - paneId
                if (current?.id == server) refreshWork(paneId)
            }
        }
    }

    internal fun ctrlEnterTerminalTask(paneId: String, frame: TerminalFrame?) {
        if (frame == null || frame.live.id != paneId || !terminalBackgroundFrameMatches(paneId, frame, frame.source.client)) {
            flash("Wait for a verified read of this pane before sending a key.")
            return
        }
        ctrlEnterForeground(paneId) { terminalBackgroundFrameMatches(paneId, frame, frame.source.client) }
    }

    private fun backgroundForeground(paneId: String, permitted: () -> Boolean) {
        val p = pane(paneId) ?: return flash(PANE_NOT_LISTED)
        backgroundSupport(p.agent, p.agentName, manual = true)?.let { flash(it); return }
        if (hasPendingQuestion(p)) { flash("Not sent: ${p.agentName} has a question open. Answer it first."); return }
        if (p.agent.equals("claude", true)) { claudeTaskKey(paneId, com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_B, permitted); return }
        val client = herdr ?: return
        if (paneId in backgroundingPanes) return
        val server = current?.id
        backgroundingPanes = backgroundingPanes + paneId
        viewModelScope.launch {
            var pressed: com.billmongan.herdrdroid.herdr.BackgroundStep? = null
            var fg: Set<Int> = emptySet()
            val muse = p.agent.equals("muse", true)
            var museTask: String? = null
            var musePreviousReceipts = 0
            val outcome = try {
                runBackgrounder(client, server, p, Backgrounder.Limits(maxPresses = if (muse) 1 else 2, maxReads = 8, pollMs = 700),
                    onPressed = { pressed = it }, permitted = permitted) { s ->
                    workScreens = workScreens + (paneId to s)
                    val step = com.billmongan.herdrdroid.herdr.backgroundStep(p.agent, s)
                    val last = pressed
                    if (muse) {
                        if (last == null) {
                            museTask = com.billmongan.herdrdroid.herdr.museForegroundTask(s)
                            musePreviousReceipts = museTask?.let {
                                com.billmongan.herdrdroid.herdr.museBackgroundReceiptCount(s, it)
                            } ?: 0
                        }
                        return@runBackgrounder last != null && museTask?.let {
                            com.billmongan.herdrdroid.herdr.museBackgroundConfirmed(s, it, musePreviousReceipts)
                        } == true
                    }
                    // Before any key: the shells this screen shows in the foreground for certain.
                    if (last == null) fg = com.billmongan.herdrdroid.herdr.shellPlaces(p.agent, s, work[paneId]?.activeProcs(p.agent).orEmpty())
                        .filterValues { it == com.billmongan.herdrdroid.herdr.RunPlace.FOREGROUND }.keys
                    // Moved: the hint the last key answered is gone (Agy: its confirmation is gone too).
                    last != null && step != last && step != com.billmongan.herdrdroid.herdr.BackgroundStep.AGY_CONFIRM
                }
            } finally {
                backgroundingPanes = backgroundingPanes - paneId
            }
            if (outcome == Backgrounder.Outcome.DONE && fg.isNotEmpty())
                movedToBackground = movedToBackground + (paneId to (fg to System.currentTimeMillis()))
            flash(when (outcome) {
                Backgrounder.Outcome.DONE -> "Moved to the background."
                Backgrounder.Outcome.TIMED_OUT -> if (muse && pressed != null)
                    "Ctrl+B reached ${p.agentName}, but the app could not verify that the shell moved."
                    else "Nothing running in the foreground in ${p.agentName} could be moved just now."
                else -> com.billmongan.herdrdroid.herdr.backgroundOutcomeText(outcome, p.agentName) ?: ""
            })
            if (current?.id == server) refreshWork(paneId)
        }
    }

    // -- Work under a pane ---------------------------------------------------------------------------

    /** The latest read of each pane's processes, subagents and background tasks. */
    var work by mutableStateOf<Map<String, com.billmongan.herdrdroid.herdr.WorkInfo>>(emptyMap())
        private set
    /** For the cards: active subagents plus running background tasks, per pane. */
    var workCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private var busyCounts by mutableStateOf<Map<String, Int>>(emptyMap())
    internal var rawWorkPanes = emptyList<Pane>()
    private var workSweep = 0L

    // Only a complete inventory poll passes complete = true; secondary refreshes (work counts,
    // quota command edits) reuse rawWorkPanes and must not prune timestamps from a partial poll.
    @JvmOverloads
    private fun applyWorkStatus(complete: Boolean = false) {
        panes = withBusy(rawWorkPanes, busyCounts)
        // 2.2.17: stamp pane changes here, where the shown list settles; screen hashes come
        // from the screens the app has read for this server.
        current?.let { s ->
            noteLastActivity(s.id, panes, workScreens.mapValues { com.billmongan.herdrdroid.herdr.sha256Hex(it.value.toByteArray()) }, complete = complete)
        }
        invalidateUnboundCarry()
        dropExpiredHermesResumes()
        current?.let {
            trackDone(it.id, panes)
            serverPanes = serverPanes + (it.id to panes)
        }
        updateWidget(panes)
    }

    /**
     * The status a card shows: an agent herdr calls idle or done while its subagents or background
     * shells still run is shown as working.
     */
    /**
     * Remembers, per server and pane, when it last turned done and when you last had it open, for
     * every server (the open one and the watched ones).
     */
    private fun trackDone(serverId: String, list: List<Pane>) {
        val tNow = System.currentTimeMillis()
        var changed = false
        list.forEach { p ->
            val k = "$serverId|${p.id}"
            when (p.status) {
                Status.DONE -> if (!doneSince.containsKey(k)) { doneSince[k] = tNow; changed = true }
                Status.WORKING, Status.NEEDS_YOU -> if (doneSince.remove(k) != null) changed = true
                else -> {}
            }
            // An agent open on screen when it finishes has been seen.
            if (serverId == current?.id && (screen as? Screen.Agent)?.paneId == p.id && foreground) { seenInApp[k] = tNow; changed = true }
        }
        if (changed) saveSeen()
    }

    /** 2.2.17: the agent that quit out of [paneId], when the open pane's screen is at its shell prompt. */
    internal fun agentExitFor(paneId: String): AgentExit? {
        val p = pane(paneId) ?: return null
        val screen = if (paneTextPane == paneId) paneText else null
        return agentExits.exit(ck(paneId), p.status, p.terminalId, screen)
    }

    /** 2.2.17: restart feedback for the exited banner in [paneId], or null. */
    internal fun agentExitNote(paneId: String): String? = agentExits.note(ck(paneId))

    /** 2.2.17: one tap on the exited banner: the agent's own resume launch at its shell prompt. */
    fun restartExitedAgent(paneId: String) {
        val target = cardTarget(paneId) ?: return
        val exit = agentExitFor(paneId) ?: return
        agentExits.restart(ck(paneId), exit, target.pane, target.connection, target.server to paneId)
    }

    internal fun requiresLivePiQuestion(pane: Pane): Boolean =
        pane.agent == "pi" && pane.status == Status.WORKING && herdr?.backend == Backend.TUI

    internal fun currentPiQuestion(pane: Pane): Prompt? = piLiveQuestion?.takeIf {
        foreground && paneReadProblem == null && paneTextPane == pane.id && pane.scrollOffset == 0 &&
            paneTextTarget?.let { target -> target.pane.sameCardOccupant(pane) && target.isCurrent(target.client) } == true
    }

    fun shownStatus(p: Pane, serverId: String? = current?.id): Status {
        // 2.2.15: a Vibe pane herdr calls blocked whose Left showed no prompt (the subagent is only running) is working.
        if (p.agent.equals("vibe", true)) {
            if (p.status != Status.NEEDS_YOU) vibeEpisode(serverId, p, end = true)
            else if (vibeEpisode(serverId, p).running) return Status.WORKING
        }
        terminalAnswerStatus(p, serverId)?.let { return it }
        // 2.2.0: herdr's stale "blocked" on an OpenCode pane whose screen shows no dialog is shown as idle.
        if (p.openCodeStaleBlock && p.status == Status.NEEDS_YOU) return Status.IDLE
        val here = serverId == current?.id
        if (here && requiresLivePiQuestion(p) && currentPiQuestion(p) != null) return Status.NEEDS_YOU
        if (here && p.status == Status.NEEDS_YOU && hermesState != Status.NEEDS_YOU) {
            currentHermesUsage(p)?.let { return if (it.composerReady) hermesState ?: Status.IDLE else Status.WORKING }
        }
        // A done, idle or working pane ignores gateway waits proven to belong to other stored
        // conversations (2.1.5; before, only a done one did, and an idle pane looked stuck on a
        // question its screen never showed). The send guards use the same proof ([hermesGatewayHolds]).
        if (here && p.agent?.lowercase() == "hermes" && p.status != Status.NEEDS_YOU) hermesState?.let {
            if (it == Status.NEEDS_YOU) {
                if (!hermesWaitsAreElsewhere(p)) return it
            } else if (p.status != Status.WORKING) return it
        }
        // herdr's "done" is idle but not yet seen at the computer. Opening the agent here counts as
        // seeing it, and after 30 minutes it counts as idle anyway. (The app never marks it seen in
        // herdr itself: that would switch the pane in front at the computer.)
        if (p.status == Status.DONE) {
            val since = doneSince["$serverId|${p.id}"] ?: return p.status
            val seen = seenInApp["$serverId|${p.id}"] ?: 0L
            if (seen >= since || System.currentTimeMillis() - since > 30 * 60_000L) return Status.IDLE
        }
        return p.status
    }

    private fun hermesWaitsAreElsewhere(pane: Pane): Boolean {
        val key = pane.sessionId?.takeIf { it.isNotBlank() } ?: return false
        val states = hermesLiveStates
        // The pane may be outside this inventory or its reported ID may be stale.
        // Require a unique stored-key match; do not guess from runtime ID or current.
        return states.count { it.sessionKey == key } == 1 &&
            states.none { it.status == "waiting" && (it.sessionKey == null || it.sessionKey == key) }
    }

    private fun withBusy(list: List<Pane>, busy: Map<String, Int>): List<Pane> = com.billmongan.herdrdroid.herdr.withBusy(list, busy)
    // When each pane last turned done, and when you last had it open here ("server|pane"). Kept
    // across launches and reconnects, so an agent you opened stays idle until it works again.
    private val doneSince = loadSeen("done")
    private val seenInApp = loadSeen("seen")

    private fun loadSeen(part: String): MutableMap<String, Long> = runCatching {
        val o = org.json.JSONObject(prefs.seenPanes).optJSONObject(part) ?: org.json.JSONObject()
        o.keys().asSequence().associateWith { o.optLong(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun saveSeen() {
        val cutoff = System.currentTimeMillis() - 7L * 86_400_000
        fun json(m: Map<String, Long>) = org.json.JSONObject(m.filterValues { it >= cutoff })
        runCatching { prefs.seenPanes = org.json.JSONObject().put("done", json(doneSince)).put("seen", json(seenInApp)).toString() }
    }

    suspend fun refreshWork(paneId: String) {
        val p = pane(paneId)?.takeUnless { it.isProbe } ?: return
        val client = herdr ?: return
        val connection = client.connectionIdentity
        quietly { it.work(p, transcriptScript) }?.let { inventory ->
            val reported = if (connection != null && com.billmongan.herdrdroid.herdr.hasVisibleWorkFooter(p.agent) && hasStableOccupant(p)) quietly { h ->
                if (h !== client) return@quietly null
                val before = h.relayPane(paneId, connection)
                    ?.takeIf { it.scrollOffset == 0 && sameOccupant(p, it) } ?: return@quietly null
                val visible = h.readStyledViewport(paneId, connection, timeoutSeconds = 2)
                val after = h.relayPane(paneId, connection)
                if (after == null || after.scrollOffset != 0 || !sameOccupant(before, after)) return@quietly null
                com.billmongan.herdrdroid.herdr.visibleBackgroundShellCount(p.agent, visible) to
                    com.billmongan.herdrdroid.herdr.visibleSubagentCount(p.agent, visible)
            } else null
            if (herdr !== client || client.connectionIdentity !== connection ||
                pane(paneId)?.let { !it.isProbe && it.sameWorkIdentity(p) } != true) return
            val fresh = inventory.copy(reportedBackgroundShells = reported?.first, reportedSubagents = reported?.second)
            // Processes that were active and are gone now are kept as finished (the last 30).
            val before = work[paneId]?.activeProcs(p.agent).orEmpty()
            val now = fresh.procs.map { it.pid }.toSet()
            val gone = before.filter { it.pid !in now }.map { EndedProc(it, System.currentTimeMillis()) }
            if (gone.isNotEmpty()) endedProcs = endedProcs + (paneId to (gone + endedProcs[paneId].orEmpty()).take(30))
            work = work + (paneId to fresh)
        }
    }

    /** A process the agent started that has since ended, and when the app noticed. */
    data class EndedProc(val proc: com.billmongan.herdrdroid.herdr.ProcInfo, val endedAt: Long)

    var endedProcs by mutableStateOf<Map<String, List<EndedProc>>>(emptyMap())
        private set

    /** Each card folder's git state, refreshed about every 30 seconds with the previews. */
    var gitInfo by mutableStateOf<Map<String, com.billmongan.herdrdroid.herdr.GitInfo>>(emptyMap())
        private set
    private var gitAt = 0L

    suspend fun refreshGit(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - gitAt < 30_000) return
        gitAt = System.currentTimeMillis()
        val cwds = panes.filter { it.agent != null && it.cwd.isNotBlank() }.map { it.cwd }.distinct()
        quietly { it.gitStatus(cwds, transcriptScript) }?.let { gitInfo = it }
    }

    /** Searches every agent's past conversations on this server. */
    suspend fun searchSessions(query: String): Result<List<com.billmongan.herdrdroid.herdr.SearchHit>> {
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching { h.search(query, transcriptScript) }
    }

    /** One past session found by search, read through the pinned reader (any folder will do). */
    suspend fun readHit(hit: com.billmongan.herdrdroid.herdr.SearchHit): Result<com.billmongan.herdrdroid.transcript.TranscriptRead> {
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        val pane = Pane(id = "search", tabId = "", workspaceId = "", agent = hit.agent, status = Status.UNKNOWN, title = "", cwd = "/")
        val s = PastSession(hit.ref, hit.db, hit.whenSec, hit.title, 0)
        return runCatching {
            val r = h.transcript(pane, s.pinCursor(), transcriptScript) ?: throw IllegalStateException("No reader for ${hit.agent}.")
            if (!r.ok) throw IllegalStateException(r.why ?: "That session couldn't be read.")
            r
        }
    }

    suspend fun refreshWorkCounts() {
        val client = herdr ?: return
        val request = ++workSweep
        val connection = client.connectionIdentity
        val requested = rawWorkPanes.associateBy { it.id }
        quietly { it.workCounts(requested.values.toList(), transcriptScript) }?.let { (counts, busy) ->
            if (herdr !== client || client.connectionIdentity !== connection || request != workSweep) return
            val unchanged = rawWorkPanes.filter { p ->
                requested[p.id]?.sameWorkIdentity(p) == true
            }.map { it.id }.toSet()
            workCounts = counts.filterKeys { it in unchanged }
            busyCounts = busy.filterKeys { it in unchanged }
            applyWorkStatus()
        }
    }

    /** One Claude subagent's log since [cursor] (its file is pinned in the cursor). */
    suspend fun readSubagent(paneId: String, cursor: String): Result<com.billmongan.herdrdroid.transcript.TranscriptRead> {
        val p = pane(paneId) ?: return Result.failure(IllegalStateException("That pane is gone."))
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching {
            val r = h.transcript(p, cursor, transcriptScript) ?: throw IllegalStateException("No agent in this pane.")
            if (!r.ok) throw IllegalStateException(r.why ?: "That subagent's log couldn't be read.")
            r
        }
    }

    suspend fun tailTask(file: String, offset: Long, before: Long = -1): Result<com.billmongan.herdrdroid.herdr.TailRead> {
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching { h.tail(file, offset, transcriptScript, before) }
    }

    /** Stops a process (and its children) in a pane, after the user confirmed it. */
    fun stopProcess(paneId: String, pid: Int, force: Boolean, done: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val h = herdr
            val r = if (h == null) Result.failure(IllegalStateException("Not connected.")) else runCatching { h.stopProcess(paneId, pid, force, transcriptScript) }
            com.billmongan.herdrdroid.diag.DiagLog.log("work", "stop ${if (force) "KILL" else "TERM"} pid $pid in $paneId: " +
                r.fold({ "sent to $it process(es)" }, { "failed: ${it.message}" }))
            done(r)
            refreshWork(paneId)
        }
    }

    // -- History and export -------------------------------------------------------------------------

    /** The open pane's agent's past sessions in its folder, newest first. Hermes history keeps ids that cannot be typed. */
    suspend fun pastSessions(paneId: String): Result<List<PastSession>> {
        val p = pane(paneId) ?: return Result.failure(IllegalStateException("That pane is gone."))
        val agent = p.agent ?: return Result.failure(IllegalStateException("No agent in this pane."))
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        if (agent == "hermes") {
            val target = menuTarget(p) ?: return Result.failure(IllegalStateException("Not connected."))
            return hermesStoredSessions(p, target, strictSession = false, resumableOnly = false)
        }
        return runCatching { h.sessions(agent, p.cwd, transcriptScript) }
    }

    /** Sessions the title-bar menu can resume. History uses [pastSessions] and keeps the rest. */
    internal suspend fun resumableSessions(paneId: String): Result<List<PastSession>> {
        val p = pane(paneId) ?: return Result.failure(IllegalStateException("That pane is gone."))
        if (p.agent != "hermes") return pastSessions(paneId)
        val target = menuTarget(p) ?: return Result.failure(IllegalStateException("Not connected."))
        return hermesStoredSessions(p, target, strictSession = false, resumableOnly = true)
    }

    /** Listing ignores a session id herdr reports during the read. A resume still requires the same session. */
    private fun hermesSessionTargetCurrent(p: Pane, target: MenuTarget, strictSession: Boolean): Boolean =
        link == Link.CONNECTED && current?.id == target.server && herdr === target.h &&
            target.h.connectionIdentity === target.connection && pane(p.id)?.let {
                (if (strictSession) it.sameCardOccupant(p) else it.sameListOccupant(p)) && it.cwd == p.cwd
            } == true

    /** The same pane for a session list: everything [sameCardOccupant] checks except the session id. */
    private fun Pane.sameListOccupant(other: Pane) = id == other.id && agent == other.agent &&
        terminalId == other.terminalId && tabId == other.tabId &&
        workspaceId == other.workspaceId && cwd == other.cwd

    private suspend fun hermesStoredSessions(
        p: Pane, target: MenuTarget, strictSession: Boolean, resumableOnly: Boolean,
    ): Result<List<PastSession>> = try {
        check(hermesSessionTargetCurrent(p, target, strictSession)) { "The Hermes pane changed. Reopen Sessions." }
        val list = target.h.sessions("hermes", p.cwd, transcriptScript, target.connection, timeoutSeconds = 8)
        check(hermesSessionTargetCurrent(p, target, strictSession)) { "The Hermes pane changed. Reopen Sessions." }
        val rows = if (resumableOnly) list.filter { it.db != null &&
            com.billmongan.herdrdroid.herdr.SessionControls.hermesId(it.ref) != null } else list
        Result.success(rows)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** One past session's conversation, read without touching the live one. */
    suspend fun readPastSession(paneId: String, s: PastSession): Result<com.billmongan.herdrdroid.transcript.TranscriptRead> {
        val p = pane(paneId) ?: return Result.failure(IllegalStateException("That pane is gone."))
        val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
        return runCatching {
            val r = h.transcript(p, s.pinCursor(), transcriptScript) ?: throw IllegalStateException("No agent in this pane.")
            if (!r.ok) throw IllegalStateException(r.why ?: "That session couldn't be read.")
            r
        }
    }

    /** Shares a conversation as a Markdown file. */
    fun exportMarkdown(context: android.content.Context, title: String, agent: String, items: List<Item>) {
        val md = toMarkdown(title, agent, items)
        val name = title.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').take(60).ifBlank { "conversation" } + ".md"
        com.billmongan.herdrdroid.ui.shareBytes(context, md.toByteArray(), name, "text/markdown", open = false)
    }

    // -- Mode, thinking and sessions (2.2.0) --------------------------------------------------------

    /** The session each open pane's terminal is in, by "server|pane", from the log reader. */
    var liveSessions by mutableStateOf<Map<String, com.billmongan.herdrdroid.transcript.LiveSession>>(emptyMap())
        private set

    /** A mode, thinking or session change running from the app, by "server|pane": what it is doing now. */
    var paneControlBusy by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** herdr's session id when the app started a new session or switched, until herdr reports another, by "server|pane". */
    private var sessionAsked by mutableStateOf<Map<String, Pair<String?, Long>>>(emptyMap())

    private class HermesSessionUnconfirmed : Exception("hermes session unconfirmed")

    /**
     * An app /resume herdr has not confirmed. Bound to the occupant and connection the command was
     * sent to, and to the agent session herdr reported then. [at] is [hermesResumeClock].
     */
    private data class HermesResumeWait(
        val requestedId: String,
        val reportedSession: String?,
        val occupant: Occupant,
        val connection: Any,
        val at: Long,
    )

    /** How long that guess may stand in for herdr's own report. */
    internal var hermesResumeWaitMs = 30_000L

    /** Clock for the guess. Tests move it; the app uses the wall clock. */
    internal var hermesResumeClock: () -> Long = { System.currentTimeMillis() }

    internal val hermesUnconfirmedNote = "Not sent: Hermes has not confirmed that session yet."

    /** An app /resume whose id herdr has not reported yet, by "server|pane". */
    private var hermesResumeWait by mutableStateOf<Map<String, HermesResumeWait>>(emptyMap())

    fun liveSession(paneId: String): com.billmongan.herdrdroid.transcript.LiveSession? = liveSessions[ck(paneId)]

    fun paneControlBusy(paneId: String): String? = paneControlBusy[ck(paneId)]

    /**
     * Whether herdr's record of the pane's session is behind the terminal (2.2.0): the agent's own
     * record names another session, or the app just started or switched one and herdr hasn't heard
     * yet (OpenCode reports a new session only when its first message is sent). Display only.
     */
    fun herdrOutOfDate(paneId: String): Boolean {
        val p = pane(paneId) ?: return false
        val spec = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(p.agent)
        if (spec?.herdrTracks == false) return false
        if (liveSession(paneId)?.herdrStale == true) return true
        // Hermes may report only on its next turn. Sending /resume isn't evidence of stale inventory.
        if (spec?.agent == "hermes") return false
        val (was, at) = sessionAsked[ck(paneId)] ?: return false
        return p.sessionId == was && System.currentTimeMillis() - at < 30 * 60_000L
    }

    /** Why [paneId] cannot take a menu action, or null when it can. A missing pane has no reason, as before. */
    private fun paneReady(paneId: String, what: String): Pair<Pane?, String?> {
        val p = pane(paneId) ?: return null to null
        if (link != Link.CONNECTED || herdr == null) return null to "$what: not connected."
        // 2.2.15: a Claude pane whose only activity is a background task or shell is idle for this.
        val status = queueStatus(p)
        if (status == Status.WORKING) return null to "${p.agentName} is working. $what once it's done."
        if (status == Status.NEEDS_YOU) return null to "${p.agentName} is waiting for an answer. $what after that."
        if (paneControlBusy[ck(paneId)] != null) return null to "$what: the last change is still being checked."
        if (rowsAhead(paneId)) return null to "$what: what you sent before it goes first."
        return p to null
    }

    /**
     * The pane for a menu action, or null. 2.2.15 (Bill: "no refusals allowed, always fix and proceed"): with
     * [retry], a pane that is working, waiting on a question, mid-change or briefly unconnected doesn't turn
     * the action away; it waits ([waitThenRun]) and runs [retry] once the pane is ready, under every check again.
     */
    private fun paneIdle(paneId: String, what: String, retry: (() -> Unit)? = null): Pane? {
        val (p, why) = paneReady(paneId, what)
        if (p == null && why != null) {
            if (retry == null || !waitThenRun(paneId, what, paneWaitWhy(paneId) ?: why, retry)) error = why
        }
        if (p != null && retry != null) menuWaitSince.remove(ck(paneId))
        return p
    }

    /** 2.2.15: why [paneReady] holds [paneId] now, said briefly, for the waiting note. */
    private fun paneWaitWhy(paneId: String): String? {
        val p = pane(paneId) ?: return null
        return when {
            link != Link.CONNECTED || herdr == null -> "the server isn't connected"
            queueStatus(p) == Status.WORKING -> "${p.agentName} is working"
            queueStatus(p) == Status.NEEDS_YOU -> "${p.agentName} is waiting for an answer"
            paneControlBusy[ck(paneId)] != null -> "the last change is still being checked"
            rowsAhead(paneId) -> "what you sent before it goes first"
            else -> null
        }
    }

    /** 2.2.15: menu actions waiting for their pane, by "server|pane", and since when the first of them waits. */
    private val menuWaits = mutableMapOf<String, Job>()
    private val menuWaitSince = mutableMapOf<String, Long>()
    /** How often a waiting menu action checks its pane, and how long it waits at most; tests shorten them. */
    internal var menuWaitPollMs = 2_000L
    internal var menuWaitLimitMs = 10 * 60_000L

    /** 2.2.20: the place in its pane's queue ([QueuedPrompt.id]'s clock) of the menu action that waits or runs there, by "server|pane". */
    private val menuPlace = mutableMapOf<String, Long>()

    /** A menu action asked for before row [id] still waits for [paneId], or any is running there now. */
    private fun menuAhead(paneId: String, id: Long = Long.MAX_VALUE): Boolean =
        paneControlBusy[ck(paneId)] != null || (menuPlace[ck(paneId)] ?: Long.MAX_VALUE) < id

    /**
     * Queued rows that go before [paneId]'s menu action: the older ones, or all of them for one tapped just now. A row
     * that needs a tap, and those that wait behind it, don't count: they may never go.
     */
    private fun rowsAhead(paneId: String): Boolean = settling(paneId) ||
        queued.asSequence().filter { it.serverId == current?.id && it.paneId == paneId }.takeWhile { !it.stuck }
            .any { it.id < (menuPlace[ck(paneId)] ?: Long.MAX_VALUE) }

    /** 2.2.15: the action waiting for [paneId] on the open server, if any (for tests and the chat's note). */
    internal fun menuActionWaiting(paneId: String): Boolean = menuWaits[ck(paneId)]?.isActive == true

    /**
     * 2.2.15 (Bill: "no refusals allowed, always fix and proceed"): instead of turning a menu action away,
     * shows it as a queued row that says why it waits (2.2.20: no note over the chat), then runs [action] again once the pane is ready ([paneReady]: connected, idle by
     * [com.billmongan.herdrdroid.herdr.inputStatus], no question, no other change running, no older queued row), still on this
     * server and with the same occupant. [action] runs every guard again (a fresh read, no draft, no
     * question or panel); if one still holds, it waits again. A newer action for the pane replaces an older
     * waiting one. After [menuWaitLimitMs] of waiting it gives up and says so. False when it won't wait.
     */
    private fun waitThenRun(paneId: String, what: String, why: String, action: () -> Unit): Boolean {
        val server = current?.id ?: return false
        val key = ck(paneId)
        val now = System.currentTimeMillis()
        val since = menuWaitSince.getOrPut(key) { now }
        if (now - since >= menuWaitLimitMs) { menuWaitSince.remove(key); return false }
        val occupant = pane(paneId)
        // Its own retry keeps its place; a newer action goes after what was sent since the one it replaces.
        if (menuWaits[key] != null || key !in menuPlace) menuPlace[key] = System.nanoTime()
        menuWaits.remove(key)?.cancel()
        if (error?.startsWith(what) == true) error = null
        menuRows = menuRows + (key to MenuRow(what, why))
        com.billmongan.herdrdroid.diag.DiagLog.log("menu", "$paneId: $what waits: $why")
        val job = viewModelScope.launch {
            while (isActive) {
                delay(menuWaitPollMs)
                // 2.2.20: with another server open it waits here, like a queued message.
                if (current?.id != server) {
                    if (System.currentTimeMillis() - since < menuWaitLimitMs) continue
                    menuWaitSince.remove(key)
                    noteSendProblem(server, paneId, "$what: not done; another server was open for ${menuWaitLimitMs / 60_000} minutes. Try again.")
                    return@launch
                }
                val p = pane(paneId) ?: continue
                if (occupant != null && !p.sameCardOccupant(occupant)) {
                    menuWaitSince.remove(key)
                    error = "$what: not done, because another agent or session is in the pane now."
                    return@launch
                }
                if (paneReady(paneId, what).first != null) break
                if (System.currentTimeMillis() - since >= menuWaitLimitMs) {
                    menuWaitSince.remove(key)
                    error = "$what: not done; the pane wasn't ready for ${menuWaitLimitMs / 60_000} minutes. Try again once it is idle."
                    return@launch
                }
            }
            if (!isActive) return@launch
            menuWaits.remove(key)
            com.billmongan.herdrdroid.diag.DiagLog.log("menu", "$paneId: $what: the pane is ready, running it now")
            action()
            // It keeps its place until it ran: what was sent after it goes after it, also when it has to wait again.
            while (paneControlBusy[key] != null) delay(200)
            if (menuWaits[key] == null) settledAt[key] = android.os.SystemClock.elapsedRealtime()
        }
        menuWaits[key] = job
        job.invokeOnCompletion {
            if (menuWaits[key] === job || menuWaits[key] == null) { menuWaits.remove(key); menuPlace.remove(key); menuRows = menuRows - key }
        }
        return true
    }

    /** 2.2.20: the waiting menu actions, by "server|pane": each shows as a queued row until it ran. */
    private data class MenuRow(val what: String, val why: String)
    private var menuRows by mutableStateOf<Map<String, MenuRow>>(emptyMap())
    internal fun linkWaitFor(paneId: String): String? = menuRows[ck(paneId)]?.what
    /** Why it waits, for its row; nothing with the link down, since the row's title says that. */
    internal fun menuWaitWhy(paneId: String): String? = menuRows[ck(paneId)]?.why?.takeUnless { linkDown }?.let { "Waits because $it." }
    internal fun cancelLinkWait(paneId: String) {
        menuWaitSince.remove(ck(paneId))
        menuWaits.remove(ck(paneId))?.cancel()
        menuPlace.remove(ck(paneId))
        menuRows = menuRows - ck(paneId)
    }

    private inline fun <T> controlling(paneId: String, what: String, block: () -> T): T {
        val key = ck(paneId)
        paneControlBusy = paneControlBusy + (key to what)
        try { return block() } finally { paneControlBusy = paneControlBusy - key }
    }

    /** What a menu action writes into the pane, through [menuWrite]: keys, or one command and Enter. */
    private sealed interface MenuInput {
        data class Keys(val keys: List<String>) : MenuInput
        data class Command(val text: String) : MenuInput
    }

    /**
     * One menu write (2.2.0, from Grok's review): through the same guarded path as a normal send. The
     * pane's dispatch lane and write gate, a fresh read of the pane and its screen, the same occupant
     * and connection, idle and at the bottom of its scrollback, an empty input line with no draft, no
     * question, dialog or usage panel, and nothing of the app's own waiting to go in. A command goes as
     * herdr's agent prompt (on herdr-core an unforced `hc send`), never typed over a question.
     * Null when it went; otherwise why it didn't.
     */
    private suspend fun menuWrite(paneId: String, expected: Occupant, h: Herdr, connection: Any,
                                  server: String, input: MenuInput, check: ((String) -> String?)? = null): String? {
        if (hermesUnconfirmed(paneId)) return "Hermes has not confirmed that session yet"
        fun allowed() = current?.id == server && herdr === h && h.connectionIdentity === connection &&
            link == Link.CONNECTED && promptLaneClear(server, paneId)
        var why: String? = null
        val port = object : LocalPromptSend.Port {
            override suspend fun pane(id: String) =
                quietly(allowBackground = true) { if (it === h) it.panes().singleOrNull { p -> p.id == id } else null }
            override suspend fun viewport(id: String) =
                quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(expected.agent)) else null }
            override fun blocked(fresh: Pane, viewport: String): Boolean {
                // 2.2.2: [check] judges the same fresh read (a toggle's mode must still be the one it was chosen for).
                why = menuWriteBlock(fresh, viewport) ?: check?.invoke(viewport)
                return why != null
            }
            override suspend fun send(fresh: Pane, text: String, permit: WritePermit) = when (input) {
                is MenuInput.Keys -> { h.sendPermittedKeys(fresh.id, input.keys, connection, permit); Unit }
                // 2.2.15: Vibe's command is typed when herdr does not run it; [menuWriteBlock] proved its box empty.
                is MenuInput.Command -> h.sendPermitted(fresh, input.text, connection, permit,
                    typedFallback = com.billmongan.herdrdroid.herdr.typedPromptFallback(fresh.agent))
            }
        }
        val r = localPromptSend.send(server, expected, (input as? MenuInput.Command)?.text ?: "", ::allowed, port, byScreen = true)
        (r.failure as? LinkDown)?.let { if (herdr === h) linkLost(it) }
        return when (r.outcome) {
            LocalPromptSend.Outcome.SENT -> null
            LocalPromptSend.Outcome.UNCERTAIN -> MENU_UNCERTAIN
            LocalPromptSend.Outcome.NO_IDENTITY -> MENU_NO_IDENTITY
            LocalPromptSend.Outcome.CONNECTION_CHANGED -> "the SSH connection changed"
            LocalPromptSend.Outcome.REFUSED ->
                why ?: "the pane isn't idle at the bottom of its screen, or the app has something waiting to go in"
        }
    }

    /** 2.2.15: menu-write outcomes that are never retried by themselves (it may have gone in; it can't be checked). */
    private val MENU_UNCERTAIN = "the app couldn't confirm it went in; check the pane"
    private val MENU_NO_IDENTITY = "herdr doesn't say which session is in the pane, so it can't be checked"

    /** Why a menu write must wait, from the fresh read: the checks of a normal send, said plainly. */
    private fun menuWriteBlock(fresh: Pane, viewport: String): String? {
        // 2.2.15: Claude Code's composer stays live while its background tasks and shells run.
        if (fresh.backgroundBusy && !takesInputDuringBackgroundWork(fresh.agent)) return "it is running work in the background"
        // 2.2.1: an informational panel over the composer is closed first when it is positively known.
        if (com.billmongan.herdrdroid.herdr.infoPanelOn(fresh.agent, viewport) != null) return panelHold(current?.id, fresh, viewport)
        com.billmongan.herdrdroid.herdr.PaneControls.writeBlock(fresh.agent, viewport)?.let { return it }
        if (blocksNormalSend(fresh, viewport)) return "a question, dialog or usage panel is open in it"
        // 2.2.15: a command that may be typed (Vibe) goes only into a box positively read as empty.
        if (com.billmongan.herdrdroid.herdr.typedPromptFallback(fresh.agent) &&
            !com.billmongan.herdrdroid.herdr.paneBoxEmpty(viewport, fresh.agent)) return "its input box couldn't be read as empty"
        return holdReasonFor(fresh.id, viewport, menuWrite = true)
    }

    /** A menu write that didn't go: said in the pane's chat, nothing sent. */
    private fun menuRefused(paneId: String, what: String, why: String, retry: (() -> Unit)? = null) {
        // 2.2.15: a guard that can clear (a draft, a question, a panel, a busy pane) holds the action, never ends it.
        if (retry != null && why != MENU_UNCERTAIN && why != MENU_NO_IDENTITY && waitThenRun(paneId, what, why, retry)) return
        menuWaitSince.remove(ck(paneId))
        error = "$what: not sent, because $why."
        com.billmongan.herdrdroid.diag.DiagLog.log("menu", "$paneId: $what refused: $why")
    }

    /** The guarded identity a menu action keeps: this server, this client and connection, this occupant. */
    private data class MenuTarget(val server: String, val h: Herdr, val connection: Any, val occupant: Occupant)

    private fun menuTarget(p: Pane): MenuTarget? {
        val h = herdr ?: return null
        val connection = h.connectionIdentity ?: return null
        val server = current?.id ?: return null
        return MenuTarget(server, h, connection, Occupant.of(p))
    }

    /**
     * Switches the pane's permission mode to [target] (2.2.0): presses the agent's own key one step at a
     * time, each press through [menuWrite], and reads the footer after each, until the footer shows
     * [target]. A target the session's cycle doesn't hold goes on round to the starting mode. It never
     * stops on a mode that approves everything that wasn't the confirmed target: it presses on to the
     * start, and if it can't get back it says so loudly, in the chat and as an alert.
     */
    fun switchMode(paneId: String, target: String, title: String = "Mode") {
        val p = paneIdle(paneId, "Change the ${title.lowercase()}") { switchMode(paneId, target, title) } ?: return
        val spec = com.billmongan.herdrdroid.herdr.PaneControls.modeMenus(p.agent).firstOrNull { it.title == title } ?: return
        val t = menuTarget(p) ?: return
        viewModelScope.launch {
            var last: String? = null
            /** 2.2.2 (from review): a press after which the mode couldn't be read at all. */
            var unread = false
            controlling(paneId, "Changing the ${title.lowercase()}…") {
                val outcome = runCatching {
                    val first = readPaneScreen(t.h, paneId, 60)
                    var mode = spec.read(first)
                    last = mode
                    // 2.2.2: where the agent has a command for this switch, it goes once, as a menu write,
                    // and the screen is read until it shows the target (or the agent's reply names it).
                    // The command is chosen from this read; the guarded write's own fresh read must show
                    // the same mode, or nothing is sent (a toggle would otherwise flip the other way).
                    val cmd = spec.commandFor(mode, target)?.takeIf { mode != null || spec.absolute }
                    if (cmd != null) {
                        val unchanged: (String) -> String? = { v ->
                            val now = spec.read(v)
                            when {
                                now != mode -> "the ${title.lowercase()} changed at the computer"
                                else -> null
                            }
                        }
                        menuCommand(paneId, t, cmd, unchanged)?.let { return@runCatching "$cmd wasn't sent, because $it" }
                        for (i in 0 until 16) {
                            kotlinx.coroutines.delay(300)
                            val after = runCatching { readPaneScreen(t.h, paneId, 60) }.getOrNull() ?: continue
                            val said = spec.replied?.invoke(first, after)
                            val seen = said ?: spec.read(after)
                            if (seen != null) last = seen
                            if (seen == target) return@runCatching null
                            if (com.billmongan.herdrdroid.herdr.PaneControls.unconfirmedApproveAll(spec, seen, target)) return@runCatching "it shows ${seen} after $cmd"
                            if (said != null) return@runCatching "${p.agentName} replied with another mode after $cmd"
                        }
                        // Nothing confirmed: if the command opened the agent's own picker, close it.
                        closeOpenedPicker(paneId, t, p.agentName)?.let { return@runCatching "the screen didn't confirm it after $cmd; $it" }
                        return@runCatching "the screen didn't confirm it after $cmd"
                    }
                    val start = mode ?: return@runCatching "the footer doesn't show the mode, so nothing was sent"
                    // A command-only menu whose command doesn't fit the mode on screen now: nothing is sent.
                    if (spec.key.isEmpty()) return@runCatching "the mode on screen changed, so nothing was sent"
                    val sw = com.billmongan.herdrdroid.herdr.PaneControls.ModeSwitcher(spec, start, target)
                    var step = sw.next(mode)
                    while (true) {
                        when (step) {
                            is com.billmongan.herdrdroid.herdr.PaneControls.Step.Done -> return@runCatching null
                            is com.billmongan.herdrdroid.herdr.PaneControls.Step.Stop -> return@runCatching step.why
                            com.billmongan.herdrdroid.herdr.PaneControls.Step.Press -> {
                                val before = mode
                                menuWrite(paneId, t.occupant, t.h, t.connection, t.server, MenuInput.Keys(listOf(spec.key)))
                                    ?.let { return@runCatching "${spec.key} wasn't sent, because $it" }
                                // The footer redraws after the key; wait for it to change, up to 2.5 s.
                                var seen: String? = before
                                for (i in 0 until 10) {
                                    kotlinx.coroutines.delay(250)
                                    seen = spec.read(readPaneScreen(t.h, paneId, 60))
                                    if (seen != before) break
                                }
                                mode = seen
                                last = seen
                                if (seen == null) {
                                    // 2.2.2 (from review): an unreadable mode after a press is unknown, never
                                    // safe: no more presses, and the alarm below says to check at the computer.
                                    unread = true
                                    return@runCatching "the mode couldn't be read after ${spec.key}"
                                }
                                step = if (seen == before) sw.unchanged(seen) else sw.next(seen)
                            }
                        }
                    }
                    @Suppress("UNREACHABLE_CODE") null
                }.getOrElse { "the pane couldn't be read (${it.message})" }
                val label = spec.options.firstOrNull { it.name == target }?.label ?: target
                val stuck = com.billmongan.herdrdroid.herdr.PaneControls.unconfirmedApproveAll(spec, last, target)
                when {
                    stuck -> modeAlarm(paneId, p, spec.options.firstOrNull { it.name == last }?.label ?: last.orEmpty(), outcome ?: "")
                    unread -> modeUnknownAlarm(paneId, p, outcome.orEmpty())
                    outcome == null -> notice = "$title: $label (confirmed on screen)"
                    else -> error = "$title not changed to $label: $outcome."
                }
                com.billmongan.herdrdroid.diag.DiagLog.log("mode", "$paneId: to $target: ${outcome ?: "done"}, now $last")
            }
            readPane(paneId)
        }
    }

    /** 2.2.2: a key press left the mode unreadable: not confirmed, said loudly in the chat, as an error and as an alert. */
    private fun modeUnknownAlarm(paneId: String, p: Pane, why: String) {
        if (p.isProbe || current?.id?.let { probePane(it, paneId) } == true) return
        val text = "${p.agentName}'s mode is not confirmed" + (if (why.isNotBlank()) " ($why)" else "") + "; check it at the computer."
        error = text
        current?.id?.let { noteSendProblem(it, paneId, text) }
        runCatching {
            val app = getApplication<Application>()
            com.billmongan.herdrdroid.notify.Notify.agentError(app, current?.id.orEmpty(), current?.name.orEmpty(), paneId, p.agentName, text)
        }
    }

    /**
     * 2.2.2 (from review): after a mode command that wasn't confirmed, a picker the agent opened instead
     * is closed through [com.billmongan.herdrdroid.herdr.closePanelAndVerify]: Esc only while the same
     * picker, with an Esc hint in its rows, is on two reads in a row, at most twice, and only "closed"
     * once the input box is back. Null when nothing was open; otherwise what happened.
     */
    private suspend fun closeOpenedPicker(paneId: String, t: MenuTarget, agentName: String): String? {
        val agent = pane(paneId)?.agent ?: return null
        fun pickerOn(v: String): Boolean {
            val text = com.billmongan.herdrdroid.herdr.forPhone(v)
            val menuOpen = detectPrompt(text, blocked = true, agent = agent)?.takeIf { it.choices.size >= 2 } != null ||
                com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(text) != null
            val escHint = text.lines().filter { it.isNotBlank() }.takeLast(6).any { Regex("""(?i)\besc\b""").containsMatchIn(it) }
            return menuOpen && escHint
        }
        val firstLook = runCatching { readPaneScreen(t.h, paneId, 60) }.getOrNull() ?: return null
        if (com.billmongan.herdrdroid.herdr.inputLineOf(firstLook, agent, menuWrite = true) == "" && !pickerOn(firstLook)) return null
        if (!pickerOn(firstLook)) return "something else is on its screen; check the pane"
        val occupant = t.occupant.toString()
        val outcome = com.billmongan.herdrdroid.herdr.closePanelAndVerify(
            stillCurrent = { current?.id == t.server && herdr === t.h && t.h.connectionIdentity === t.connection && pane(paneId)?.agent == agent },
            readState = {
                val v = readPaneScreen(t.h, paneId, 60)
                when {
                    pickerOn(v) -> com.billmongan.herdrdroid.herdr.PanelState.Open(com.billmongan.herdrdroid.herdr.UsageOverlay(occupant, v))
                    com.billmongan.herdrdroid.herdr.inputLineOf(v, agent, menuWrite = true) == "" -> com.billmongan.herdrdroid.herdr.PanelState.Closed
                    else -> com.billmongan.herdrdroid.herdr.PanelState.Stop("the screen shows something else")
                }
            },
            sendEscape = { shown ->
                val again = readPaneScreen(t.h, paneId, 60)
                if (again != shown.visible || hermesUnconfirmed(paneId)) false else { t.h.sendKeys(paneId, "esc"); true }
            },
            settle = { kotlinx.coroutines.delay(PANEL_SETTLE_MS) },
        )
        com.billmongan.herdrdroid.diag.DiagLog.log("mode", "$paneId: picker after a mode command: " +
            if (outcome.closed) "closed, ${outcome.escapes} Esc" else "not closed, ${outcome.why}")
        return if (outcome.closed) "$agentName opened its own picker instead, so it was closed and nothing was switched"
            else "$agentName opened its own picker, and it couldn't be closed (${outcome.why}); close it at the computer"
    }

    /** The mode switch ended on a mode that approves every tool the user didn't pick: said in the chat, as an error and as an alert. */
    private fun modeAlarm(paneId: String, p: Pane, mode: String, why: String) {
        if (p.isProbe || current?.id?.let { probePane(it, paneId) } == true) return
        val text = "${p.agentName} is in $mode, which approves every tool, and the app couldn't switch it back" +
            (if (why.isNotBlank()) " ($why)" else "") + ". Change its mode at the computer now."
        error = text
        current?.id?.let { noteSendProblem(it, paneId, text) }
        runCatching {
            val app = getApplication<Application>()
            com.billmongan.herdrdroid.notify.Notify.agentError(app, current?.id.orEmpty(), current?.name.orEmpty(), paneId, p.agentName, text)
        }
    }

    /**
     * One command typed into the pane through [menuWrite]; null when it went. 2.2.2 (from review): where
     * typed spaces can't be told from an empty box (Oh My Pi, Copilot), the agent's own delete-to-line-
     * start key goes first, through the same guarded write (a no-op on an empty line), so the command
     * never goes in after spaces as a chat message.
     */
    private suspend fun menuCommand(paneId: String, t: MenuTarget, text: String, check: ((String) -> String?)? = null): String? {
        com.billmongan.herdrdroid.herdr.AgentComposers.clearKey(t.occupant.agent)?.let { k ->
            menuWrite(paneId, t.occupant, t.h, t.connection, t.server, MenuInput.Keys(listOf(k)), check)?.let { return "$k wasn't sent, because $it" }
            kotlinx.coroutines.delay(200)
        }
        return menuWrite(paneId, t.occupant, t.h, t.connection, t.server, MenuInput.Command(text), check)
    }

    /** Sets the pane's thinking level with the agent's own command and confirms it from the screen (2.2.0). */
    fun setThinking(paneId: String, level: String) {
        val p = paneIdle(paneId, "Change the thinking level") { setThinking(paneId, level) } ?: return
        val spec = com.billmongan.herdrdroid.herdr.PaneControls.thinking(p.agent) ?: return
        if (level !in spec.levels) return
        val t = menuTarget(p) ?: return
        viewModelScope.launch {
            controlling(paneId, "Setting thinking to $level…") {
                val before = runCatching { readPaneScreen(t.h, paneId, 80) }.getOrNull()
                val refused = if (before == null) "the pane couldn't be read" else menuCommand(paneId, t, spec.command(level))
                if (refused != null) { menuRefused(paneId, "Thinking", refused) { setThinking(paneId, level) }; return@controlling }
                menuWaitSince.remove(ck(paneId))
                var seen = false
                for (i in 0 until 16) {
                    kotlinx.coroutines.delay(300)
                    val after = runCatching { readPaneScreen(t.h, paneId, 80) }.getOrNull() ?: continue
                    if (com.billmongan.herdrdroid.herdr.PaneControls.thinkingConfirmed(spec, level, before!!, after)) { seen = true; break }
                }
                if (seen) { notice = "Thinking: $level (confirmed on screen)"; efforts = efforts + (paneId to level) }
                else error = "Sent ${spec.command(level)}, but the screen didn't confirm it. Check the pane: the model may not offer $level."
            }
            readPane(paneId)
        }
    }

    /** Starts a new session in the pane with the agent's own command (2.2.0); the chat follows the terminal. */
    fun newSession(paneId: String) {
        val p = paneIdle(paneId, "Start a new session") { newSession(paneId) } ?: return
        val spec = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(p.agent) ?: return
        sessionCommand(paneId, p, "New session", spec.newCommand, retry = { newSession(paneId) }) {}
    }

    /**
     * Switches the pane to past session [s] with the agent's resume command; where that takes no id it
     * opens the agent's own picker and calls [onPicker], so the app reads the picker as a menu.
     */
    fun resumeSession(paneId: String, s: PastSession, onPicker: () -> Unit) {
        val p = paneIdle(paneId, "Switch sessions") { resumeSession(paneId, s, onPicker) } ?: return
        val spec = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(p.agent) ?: return
        val cmd = spec.resume(s)
        if (cmd != null) sessionCommand(paneId, p, "Switch sessions", cmd, retry = { resumeSession(paneId, s, onPicker) }) {}
        else spec.picker?.let { sessionCommand(paneId, p, "Session picker", it, retry = { resumeSession(paneId, s, onPicker) }, onSent = onPicker) }
    }

    /** Recheck the same native list before a title-bar choice may send /resume. The resumed id, once it was sent. */
    internal suspend fun resumeHermesSession(paneId: String, selected: PastSession): Result<String> {
        val (ready, why) = paneReady(paneId, "Switch sessions")
        val p = ready ?: return Result.failure(IllegalStateException(why ?: "The Hermes pane isn't ready to switch sessions."))
        if (p.agent != "hermes") return Result.failure(IllegalStateException("The Hermes pane changed. Reopen Sessions."))
        val target = menuTarget(p) ?: return Result.failure(IllegalStateException("Not connected."))
        return controlling(paneId, "Switch sessions…") {
            val rows = hermesStoredSessions(p, target, strictSession = true, resumableOnly = true)
                .getOrElse { return@controlling Result.failure(it) }
            val row = rows.singleOrNull { it.ref == selected.ref && it.db == selected.db }
                ?: return@controlling Result.failure(HermesSessionGone(
                    "That session is no longer available. The list has been refreshed.", rows))
            val command = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(p.agent)?.resume(row)
                ?: return@controlling Result.failure(IllegalStateException("Hermes can't resume that session by ID."))
            val refused = menuCommand(paneId, target, command)
            if (refused != null) return@controlling Result.failure(IllegalStateException("Couldn't switch sessions: $refused."))
            val now = pane(paneId)
            if (now == null || Occupant.of(now) != target.occupant) {
                return@controlling Result.failure(IllegalStateException("Couldn't switch sessions: the pane changed before the resume could be followed."))
            }
            hermesResumeWait = hermesResumeWait + (ck(paneId) to HermesResumeWait(
                row.ref, now.sessionId, target.occupant, target.connection, hermesResumeClock(),
            ))
            viewModelScope.launch {
                readPane(paneId)
                rebindSoon(paneId)
            }
            Result.success(row.ref)
        }
    }

    /**
     * After the guess's clock runs out, sends stay off until a transcript for herdr's reported
     * session has been applied on this same pane, seat, and connection. The open chat reads
     * [hermesPendingSession] while drawing, so the clock is applied here instead of in that getter:
     * one update drops the guess, hides its transcript, and arms the hold.
     */
    private data class HermesRebindHold(
        val reportedSession: String?,
        val seat: Occupant,
        val connection: Any,
    )

    /** A log read's pane, seat, and connection, plus the session id it was aimed at. */
    private data class LogBound(
        val sessionId: String?,
        val seat: Occupant,
        val connection: Any?,
    )

    private var hermesRebindHold by mutableStateOf<Map<String, HermesRebindHold>>(emptyMap())

    /** Same occupant apart from the session id and the folder. A working agent's folder moves on its own. */
    private fun logSeat(p: Pane) =
        Occupant.of(p).copy(cwd = "", sessionId = null)

    /** 2.2.20: the read the open chat's items came from; null until this visit's first one. */
    private var transcriptOwner: LogBound? = null

    /** False when the chat on screen is known to be another session's than [p]'s (a new one has not been read yet). */
    internal fun chatIsOf(p: Pane): Boolean = transcriptPane != p.id ||
        transcriptOwner?.let { it.seat == logSeat(p) && it.sessionId == paneForLogRead(p).sessionId } != false

    private fun logBound(p: Pane, reading: Pane) =
        LogBound(reading.sessionId, logSeat(p), herdr?.connectionIdentity)

    /** The pane, seat, and connection captured when the read started are still the ones on screen. */
    private fun logBoundCurrent(paneId: String, bound: LogBound): Boolean {
        if (bound.connection == null || herdr?.connectionIdentity !== bound.connection) return false
        val now = pane(paneId) ?: return false
        if (logSeat(now) != bound.seat) return false
        return now.agent != "hermes" || paneForLogRead(now).sessionId == bound.sessionId
    }

    /** True while herdr still reports the session the /resume was sent against. The clock is separate. */
    private fun HermesResumeWait.matches(p: Pane): Boolean {
        if (herdr?.connectionIdentity !== connection) return false
        if (Occupant.of(p) != occupant) return false
        return p.sessionId == reportedSession
    }

    private fun HermesResumeWait.expired(): Boolean = hermesResumeClock() - at >= hermesResumeWaitMs

    private fun rearmHermesRebindHold(key: String, paneId: String, p: Pane?) {
        hideExpiredHermesTranscript(paneId)
        val conn = herdr?.connectionIdentity
        hermesRebindHold = if (p != null && p.agent == "hermes" && conn != null) {
            hermesRebindHold + (key to HermesRebindHold(p.sessionId, logSeat(p), conn))
        } else {
            hermesRebindHold - key
        }
    }

    /**
     * Apply a resume whose clock ran out or whose identity ceased to match: confirm cleanly when
     * herdr now reports the requested session on the same seat and connection, otherwise hide the
     * stale transcript and hold sends until a transcript read for the new identity lands.
     */
    private fun settleHermesResume(paneId: String) {
        val key = ck(paneId)
        val p = pane(paneId)
        hermesRebindHold[key]?.let { hold ->
            val same = p != null && p.agent == "hermes" && herdr?.connectionIdentity === hold.connection &&
                logSeat(p) == hold.seat && p.sessionId == hold.reportedSession
            if (!same) rearmHermesRebindHold(key, paneId, p)
        }
        val wait = hermesResumeWait[key] ?: return
        if (p == null) {
            hermesResumeWait = hermesResumeWait - key
            rearmHermesRebindHold(key, paneId, null)
            return
        }
        if (wait.matches(p) && !wait.expired()) return
        val confirmed = p.agent == "hermes" && p.sessionId == wait.requestedId &&
            herdr?.connectionIdentity === wait.connection &&
            logSeat(p) == wait.occupant.copy(cwd = "", sessionId = null)
        hermesResumeWait = hermesResumeWait - key
        if (confirmed) {
            hermesRebindHold = hermesRebindHold - key
        } else {
            rearmHermesRebindHold(key, paneId, p)
        }
    }

    /** The expired guess's chat is not herdr's session. Hide it, including the copy kept for this pane. */
    private fun hideExpiredHermesTranscript(paneId: String) {
        transcriptCache.remove(ck(paneId))
        current?.id?.let { clearPersistedChat(it, paneId, questions = false) }
        liveSessions = liveSessions - ck(paneId)
        if (transcriptPane != paneId) return
        blankTranscript(paneId)
    }

    private fun blankTranscript(paneId: String) {
        transcriptCursor = ""
        transcriptItems = emptyList()
        transcriptTimes = emptyMap()
        transcriptLogTimes = emptyMap()
        transcriptSeen = emptyMap()
        transcriptShown = emptyMap()
        transcriptMore = false
        transcriptTitle = null
        transcriptStart = -1L
        transcriptFile = null
        transcriptAnsweredVisit = -1L
        transcriptWaitReads = 0
        transcriptSlowReads = 0
        transcriptGaveUp = false
        transcriptState = if (hasTranscriptReader(paneId)) TranscriptMode.UNKNOWN else TranscriptMode.OFF
    }

    /** Pane-list updates expire a guess whose clock ran out and drop one whose pane is gone. */
    private fun dropExpiredHermesResumes() {
        if (hermesResumeWait.isEmpty() && hermesRebindHold.isEmpty()) return
        val prefix = "${current?.id}|"
        val keys = (hermesResumeWait.keys + hermesRebindHold.keys).toSet()
        for (key in keys) {
            if (!key.startsWith(prefix)) {
                hermesResumeWait = hermesResumeWait - key
                hermesRebindHold = hermesRebindHold - key
                transcriptCache.remove(key)
                if ('|' in key) clearPersistedChat(key.substringBefore('|'), key.substringAfter('|'), questions = false)
                liveSessions = liveSessions - key
                continue
            }
            val open = panes.firstOrNull { ck(it.id) == key }
            if (open == null) {
                val id = key.removePrefix(prefix)
                hermesResumeWait = hermesResumeWait - key
                hermesRebindHold = hermesRebindHold - key
                hideExpiredHermesTranscript(id)
            } else settleHermesResume(open.id)
        }
    }

    /** A read of herdr's session, on the seat and connection the hold was armed for, ends the hold. */
    private fun releaseHermesRebind(paneId: String, bound: LogBound) {
        val key = ck(paneId)
        val hold = hermesRebindHold[key] ?: return
        val p = pane(paneId) ?: return
        if (bound.sessionId != hold.reportedSession || p.sessionId != hold.reportedSession) return
        if (logSeat(p) != bound.seat || logSeat(p) != hold.seat) return
        if (herdr?.connectionIdentity !== bound.connection || herdr?.connectionIdentity !== hold.connection) return
        hermesRebindHold = hermesRebindHold - key
    }

    /**
     * The session the Hermes mark and the open chat follow after an app /resume, or null to use
     * herdr's report. Null once herdr names another session, or the pane or connection is replaced.
     * The clock does not change this by itself: [settleHermesResume] drops the guess and the
     * transcript together. Does not write state: the open chat reads it while drawing.
     */
    internal fun hermesPendingSession(paneId: String): String? {
        val p = pane(paneId) ?: return null
        val wait = hermesResumeWait[ck(paneId)] ?: return null
        if (!wait.matches(p)) return null
        return wait.requestedId
    }

    /**
     * Nothing may be typed into this pane: the open chat is still the unconfirmed resume, or that
     * resume just expired and herdr's session has not been read back yet. Writes the expiry
     * transition, so the open chat must not call it while drawing.
     */
    internal fun hermesUnconfirmed(paneId: String, keysOnly: Boolean = false, pureKey: Boolean = false): Boolean {
        settleHermesResume(paneId)
        if (pureKey) return false
        val p = pane(paneId) ?: return false
        if (p.agent != "hermes") return false
        val shown = hermesPendingSession(paneId)
        if (shown != null && shown != p.sessionId) return true
        // 2.2.15 (Bill: Hermes would not take card answers): the rebind hold guards what the open CHAT shows after a
        // session change and ends only when that chat reads the transcript, which the Questions screen never does. A
        // card answer goes to the pane's own screen under its digest check, so only an app /resume still waiting for
        // herdr's report holds it. Typed terminal keys and chat messages are still held (2.2.12 rule).
        return !keysOnly && hermesRebindHold.containsKey(ck(paneId))
    }

    /** Put [text] back in the message box. A refused send must not stay queued to go out later. */
    private fun keepUnconfirmedDraft(paneId: String, text: String) {
        // 2.2.17: a Send a secret path is never put into a message box; it was saved, and the notice says where.
        if (text.isBlank() || com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(text)) return
        val key = draftKey(current?.id.orEmpty(), paneId)
        if (draftsInFlight[key] == text || draftsInFlightWire[key] == text) {
            draftsInFlight.remove(key)
            draftsInFlightWire.remove(key)
        }
        val draft = composerDraft(paneId)
        if (draft == text || draft.lineSequence().any { it == text }) return
        setComposerDraft(paneId, if (draft.isBlank()) text else draft.trimEnd() + "\n" + text)
    }

    /** True when the send was refused because the open chat and the pane disagree. */
    private fun refuseUnconfirmedSend(paneId: String, text: String? = null, keysOnly: Boolean = false, pureKey: Boolean = false): Boolean {
        if (!hermesUnconfirmed(paneId, keysOnly, pureKey)) return false
        if (text != null) keepUnconfirmedDraft(paneId, text)
        flash(hermesUnconfirmedNote)
        return true
    }

    /** Drop a resume guess that no longer matches the pane herdr is reporting, and expire one whose clock ran out. */
    internal fun noteHermesResumeReported(paneId: String) {
        val open = (hermesResumeWait.keys + hermesRebindHold.keys)
            .mapNotNull { key -> panes.firstOrNull { ck(it.id) == key }?.id }
            .toSet()
        (open + paneId).forEach { settleHermesResume(it) }
    }

    /** The pane the log reader follows. After an app /resume, that is the resumed session until the guess ends. */
    internal fun paneForLogRead(p: Pane): Pane {
        if (p.agent != "hermes") return p
        val shown = hermesPendingSession(p.id) ?: return p
        if (shown == p.sessionId) return p
        return p.copy(sessionId = shown)
    }

    /** Opens the agent's own session picker (2.2.0); [onSent] starts reading it as a menu. */
    fun openSessionPicker(paneId: String, onSent: () -> Unit) {
        val p = paneIdle(paneId, "Open the session picker") { openSessionPicker(paneId, onSent) } ?: return
        val cmd = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(p.agent)?.picker ?: return
        sessionCommand(paneId, p, "Session picker", cmd, retry = { openSessionPicker(paneId, onSent) }, onSent = onSent)
    }

    private fun sessionCommand(paneId: String, p: Pane, what: String, cmd: String, retry: (() -> Unit)? = null, onSent: () -> Unit) {
        val t = menuTarget(p) ?: return
        viewModelScope.launch {
            controlling(paneId, "$what…") {
                val refused = menuCommand(paneId, t, cmd)
                if (refused != null) { menuRefused(paneId, what, refused, retry); return@controlling }
                menuWaitSince.remove(ck(paneId))
                // A new session or picker switch sent before herdr reports an app resume supersedes that resume:
                // drop its wait so the log read and the pending session follow this command, not the old guess.
                hermesResumeWait = hermesResumeWait - ck(paneId)
                sessionAsked = sessionAsked + (ck(paneId) to (p.sessionId to System.currentTimeMillis()))
                onSent()
            }
            readPane(paneId)
            rebindSoon(paneId)
        }
    }

    /** Running "herdr out of date" re-read loops, by "server|pane" (2.2.12). */
    private val staleJobs = HashMap<String, Pair<String, kotlinx.coroutines.Job>>()

    /** The wait before re-read number [attempt]; tests shorten it. */
    internal var staleDelayMs: (Int) -> Long = { com.billmongan.herdrdroid.herdr.SessionRefresh.delayMs(it) }

    private fun staleToken(paneId: String): String? =
        if ((screen as? Screen.Agent)?.paneId == paneId) com.billmongan.herdrdroid.herdr.SessionRefresh.token(current?.id, paneId, paneVisit) else null

    /**
     * 2.2.12: while herdr's session for the open pane is behind the terminal's, re-reads the pane list (herdr's
     * answer) and the log on a backoff (10 s, 20 s, 40 s ... capped at three minutes) until herdr catches up.
     * One loop per open pane and visit, started on a changed reading and on opening the pane; a pane id reused
     * on another server or in a later visit never continues an old loop. The app never reports a session to herdr.
     */
    private fun pollStaleHerdr(paneId: String) {
        val key = ck(paneId)
        val token = staleToken(paneId) ?: return
        val old = staleJobs[key]
        val activeToken = old?.takeIf { it.second.isActive }?.first
        if (!com.billmongan.herdrdroid.herdr.SessionRefresh.needsStart(liveSession(paneId), activeToken, token)) return
        old?.second?.cancel()
        lateinit var job: kotlinx.coroutines.Job
        job = viewModelScope.launch {
            var attempt = 0
            while (com.billmongan.herdrdroid.herdr.SessionRefresh.keepPolling(liveSession(paneId), token, staleToken(paneId))) {
                kotlinx.coroutines.delay(staleDelayMs(attempt++))
                if (staleToken(paneId) != token) break
                refreshPanes(allowBackground = true)
                // refreshPanes suspends: the server or visit may have changed meanwhile, and the pane id may
                // now be another occupant's. Check again before reading the log.
                if (!com.billmongan.herdrdroid.herdr.SessionRefresh.keepPolling(liveSession(paneId), token, staleToken(paneId))) break
                readTranscript(paneId, allowBackground = true)
            }
            if (staleJobs[key]?.second === job) staleJobs.remove(key)
        }
        staleJobs[key] = token to job
    }

    /**
     * Reads the log again a few times after a session change, so the chat rebinds to the terminal's
     * session at once: the reader finds the new session and starts the chat afresh from it.
     */
    private fun rebindSoon(paneId: String) {
        viewModelScope.launch {
            for (wait in listOf(1_500L, 3_000L, 6_000L)) {
                kotlinx.coroutines.delay(wait)
                if ((screen as? Screen.Agent)?.paneId != paneId) return@launch
                if (pane(paneId)?.agent == "hermes") refreshPanes()
                readTranscript(paneId)
            }
        }
    }

    // -- Agent errors (2.2.0) ------------------------------------------------------------------------

    /**
     * Errors acknowledged on the phone, by server, pane, session and the error's own identity
     * (2.2.0, Bill: "should clear the error on the pane when I acknowledge the notice in the app").
     * OpenCode draws its error in the transcript, where no key removes it, so clearing it means the
     * app stops showing it: the same error stays cleared, and a new one shows again.
     */
    private val acknowledgedErrors = mutableStateMapOf<String, Long>()
    /** Errors already retried once, by the same key: Retry never sends twice. */
    private val retriedErrors = mutableStateMapOf<String, Long>()

    private fun errorKey(serverId: String?, pane: Pane, notice: com.billmongan.herdrdroid.herdr.AgentErrorNotice) =
        listOf(serverId.orEmpty(), pane.id, pane.sessionId.orEmpty(), notice.identity).joinToString("|")

    internal fun errorAcknowledged(serverId: String?, pane: Pane, notice: com.billmongan.herdrdroid.herdr.AgentErrorNotice): Boolean =
        errorKey(serverId, pane, notice) in acknowledgedErrors

    /** The error card for the open pane, or null when there is none or it was acknowledged. */
    fun errorNoticeFor(pane: Pane, screen: String): com.billmongan.herdrdroid.herdr.AgentErrorNotice? =
        com.billmongan.herdrdroid.herdr.agentErrorNotice(screen, pane.agent, pane.agentName)
            ?.takeUnless { errorAcknowledged(current?.id, pane, it) }

    /** Acknowledge: the card goes, and so does the pane's error alert. Nothing is typed into the pane. */
    fun acknowledgeError(pane: Pane, notice: com.billmongan.herdrdroid.herdr.AgentErrorNotice) {
        val serverId = current?.id
        acknowledgedErrors[errorKey(serverId, pane, notice)] = System.currentTimeMillis()
        com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${pane.id}: error acknowledged (${notice.summary})")
        if (serverId != null) runCatching { Notify.clear(getApplication<Application>(), serverId, pane.id) }
    }

    /**
     * The message Retry would resend, or null: the message the phone itself last sent to [pane]
     * on this server, when it is exactly the one above OpenCode's failed turn, and it was not
     * retried for this error already. A message from elsewhere (typed at the computer, or the app's
     * own notice) is never resent.
     */
    fun retryTextFor(pane: Pane, notice: com.billmongan.herdrdroid.herdr.AgentErrorNotice): String? {
        val shown = notice.retryText ?: return null
        val (paneId, text) = lastSent ?: return null
        if (paneId != pane.id || errorKey(current?.id, pane, notice) in retriedErrors) return null
        fun norm(t: String) = t.trim().replace(Regex("\\s+"), " ")
        return text.takeIf { norm(it) == norm(shown) }
    }

    /**
     * Retry: the same message once more, through the usual guarded send (a fresh read, no dialog,
     * an empty input box, held while a draft is typed), only while the agent is not working.
     */
    fun retryAfterError(pane: Pane, notice: com.billmongan.herdrdroid.herdr.AgentErrorNotice) {
        val text = retryTextFor(pane, notice) ?: return
        val fresh = pane(pane.id) ?: return
        val shown = if (fresh.status == Status.WORKING && queueStatus(fresh) == Status.IDLE) Status.IDLE else shownStatus(fresh)
        if (shown == Status.WORKING || shown == Status.NEEDS_YOU) {
            // 2.2.15: queued, and sent once the agent is ready. Its row says so.
            if (enqueue(pane.id, text)) retriedErrors[errorKey(current?.id, pane, notice)] = System.currentTimeMillis()
            else error = "${pane.agentName} isn't idle. Retry once it is."
            return
        }
        retriedErrors[errorKey(current?.id, pane, notice)] = System.currentTimeMillis()
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "${pane.id}: retry after error (${notice.summary})")
        sendMessage(fresh, text)
    }

    // -- Model -------------------------------------------------------------------------------------

    /** Types a model command into an idle pane and presses Enter (the agent's own picker answers it). */
    fun runCommand(paneId: String, command: String, sent: () -> Unit = {}) {
        val p = paneIdle(paneId, "Change the model") { runCommand(paneId, command, sent) } ?: return
        if (queueStatus(p) != Status.IDLE && queueStatus(p) != Status.DONE) return
        val t = menuTarget(p) ?: return
        viewModelScope.launch {
            val why = controlling(paneId, "model") {
                menuWrite(paneId, t.occupant, t.h, t.connection, t.server, MenuInput.Command(command))
            }
            if (why != null) { menuRefused(paneId, "Change the model", why) { runCommand(paneId, command, sent) }; return@launch }
            menuWaitSince.remove(ck(paneId))
            if (herdr === t.h && t.connection === t.h.connectionIdentity && (screen as? Screen.Agent)?.paneId == paneId) sent()
        }
    }

    private val modelPicker = ModelPicker(this, { link == Link.CONNECTED && herdr != null }, ::sendModelPickerInput)

    val modelChoices get() = modelPicker.modelChoices
    val modelResult get() = modelPicker.modelResult
    internal var modelPollMs: Long
        get() = modelPicker.modelPollMs
        set(value) { modelPicker.modelPollMs = value }
    internal var modelStepTimeoutMs: Long
        get() = modelPicker.modelStepTimeoutMs
        set(value) { modelPicker.modelStepTimeoutMs = value }

    fun changeModelByName(paneId: String, name: String) = modelPicker.changeModelByName(paneId, name)
    fun loadOpenCodeModels(paneId: String) = modelPicker.loadOpenCodeModels(paneId)
    fun chooseOpenCodeModel(paneId: String, label: String) = modelPicker.chooseOpenCodeModel(paneId, label)
    fun closeOpenCodeModels(paneId: String) = modelPicker.closeOpenCodeModels(paneId)

    private fun sendModelPickerInput(
        paneId: String, frame: TerminalFrame?, text: String?, key: String?, step: StepPermit,
        delivered: () -> Unit, finished: () -> Unit, uncertain: () -> Unit,
    ) {
        sendTerminalInput(paneId, frame, delivered = delivered, finished = finished,
            typing = text != null, ephemeral = true, dropped = finished,
            onUncertain = uncertain, revoked = { step.revoked }, stepAdmitted = { step.admitted }) { h, live, connection, current ->
            if (text != null) h.sendTerminalInput(live, connection, current, emptyList(), text, step)
            else h.sendTerminalInput(live, connection, current, listOf(key!!), null, step)
        }
    }

    // -- Forwarding -------------------------------------------------------------------------------

    /** Text waiting to be put in a pane's message box, per (server, pane) (2.1.1: pane ids repeat across servers). */
    internal val prefills = mutableStateMapOf<String, String>()

    internal fun prefillKey(serverId: String?, paneId: String) = "$serverId|$paneId"

    /** Opens [to] with a reply from another agent already in its message box. */
    fun forward(text: String, from: Pane?, to: Pane) {
        prefills[prefillKey(current?.id, to.id)] = "From ${from?.agentName ?: "another agent"}:\n\n" + text.trim() + "\n\n"
        openPane(to.id)
    }

    fun takePrefill(paneId: String): String? = prefills.remove(prefillKey(current?.id, paneId))

    // ---- Unsent drafts in the message box (2.2.7) ------------------------------------------------

    /**
     * 2.2.7 (Bill: "unsent text typed into the message box can disappear when switching screens
     * briefly and returning"): each pane's unsent text, by server and pane, kept here rather than
     * in the screen, so it outlives Settings, the server list, another pane and a configuration
     * change; sealed on the phone for a few hours so a brief app switch that ends the process
     * keeps it too. Never shown in another pane or server, never sent by itself.
     */
    internal val composerDrafts = mutableStateMapOf<String, String>()
    /** Text handed to a send and not yet delivered, by the same key (see [composerDraft]). */
    internal val draftsInFlight = mutableStateMapOf<String, String>()
    /** Exact wire text of an in-flight wrapped send when different from its [draftsInFlight] recovery text. */
    internal val draftsInFlightWire = mutableStateMapOf<String, String>()
    internal fun draftKey(serverId: String, paneId: String) = "$serverId|$paneId"
    private val draftStore = app.getSharedPreferences("composer-drafts", android.content.Context.MODE_PRIVATE)
    private var draftSave: Job? = null

    /**
     * The unsent text for [paneId] on the open server. A send that was never delivered (its pending
     * row was removed) gives its text back here; while its pending row is up (with Resend), it
     * does not, so a message never shows in two places to be sent twice.
     */
    fun composerDraft(paneId: String): String {
        val sid = current?.id.orEmpty()
        val key = draftKey(sid, paneId)
        composerDrafts[key]?.let { return it }
        val back = draftsInFlight[key] ?: return ""
        val wire = draftsInFlightWire[key] ?: back
        return if (pendingSends.any { it.isFor(sid, paneId) && it.text == wire }) "" else back
    }

    /**
     * 2.2.19: an unsent text goes back to the message box of [paneId] on [sid], under what is there. Text that was
     * taken from that box for this same send ([draftsInFlight]) is that text, not more of it.
     */
    private fun putBackInDraft(sid: String, paneId: String, text: String) {
        val key = draftKey(sid, paneId)
        val taken = draftsInFlight[key]
        val wire = draftsInFlightWire[key] ?: taken
        val own = taken != null && wire == text
        val other = taken?.takeUnless { own || pendingSends.any { p -> p.isFor(sid, paneId) && p.text == wire } }
        val draft = composerDrafts[key] ?: other.orEmpty()
        val back = if (own) checkNotNull(taken) else text
        setDraft(sid, paneId, if (draft.isBlank()) back else draft.trimEnd() + "\n" + back)
    }

    fun setComposerDraft(paneId: String, text: String) = setDraft(current?.id.orEmpty(), paneId, text)

    private fun setDraft(sid: String, paneId: String, text: String) {
        val key = draftKey(sid, paneId)
        if (text.isEmpty()) composerDrafts.remove(key) else composerDrafts[key] = text
        if (text.isNotEmpty()) {
            draftsInFlight.remove(key)
            draftsInFlightWire.remove(key)
        }
        saveDrafts()
    }

    /** The message box sends [text]: it leaves the box now, and its draft ends once delivered. */
    fun sendFromComposer(pane: Pane, text: String) = sendFromComposer(pane, text, recoveryText = text)

    private fun sendFromComposer(pane: Pane, text: String, recoveryText: String) {
        if (refuseUnconfirmedSend(pane.id, recoveryText)) return
        val sid = current?.id.orEmpty()
        val key = draftKey(sid, pane.id)
        composerDrafts.remove(key)
        draftsInFlight[key] = recoveryText
        if (text != recoveryText) draftsInFlightWire[key] = text else draftsInFlightWire.remove(key)
        saveDrafts()
        sendMessage(pane, text) {
            if (draftsInFlight[key] == recoveryText && (draftsInFlightWire[key] ?: recoveryText) == text) {
                draftsInFlight.remove(key)
                draftsInFlightWire.remove(key)
            }
        }
    }

    /** 2.2.15 (Codex's review 3): the text each pane's message box is answering a question with, while in flight. */
    private val composerAnswering: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    /**
     * 2.2.15 (Codex's review 3; PR #31 review 2): [text] is the answer the message box is already sending to
     * [paneId] (still in flight): the same answer, not a new message. Every send of it stops here.
     */
    private fun holdsInFlightAnswer(paneId: String, text: String): Boolean {
        if (!answerInFlight(paneId) || composerAnswering[draftKey(current?.id.orEmpty(), paneId)] != text) return false
        flashNote(ANSWER_ALREADY_SENDING)
        return true
    }

    /** 2.2.14: where [sendComposerText] put the message box's text. */
    internal enum class ComposerRoute { SENT, QUEUED, ANSWERING, TERMINAL, NONE }

    /**
     * 2.2.14 (Bill: "HerdrDroid still says 'updated' and refuses input even though no question is active";
     * the Terminal view refused him too): the message box's Send. Only a question card the reads confirmed
     * ([liveQuestion], never the "Reading it..." or couldn't-read card) changes where the text goes:
     * - Terminal view: sent as an ordinary message (typed, Enter, read-back) when no question shows; a question
     *   with a typed-answer row is answered through it exactly as in Chat ([answerTyped], 2.2.15); otherwise (an
     *   approval) queued behind it, never typed into (2.2.15).
     * - Chat, a live question with a typed-answer row: the text answers through that row.
     * - Chat, a live question without one (or [holdForAgent]): queued behind it, as before.
     * - Otherwise an ordinary message. Its own send reads the pane first ([checkedSendBlocked]): a dialog
     *   found there holds it (never typed into); a stale blocked status with the empty composer back does not.
     */
    internal fun sendComposerText(
        pane: Pane, text: String, liveQuestion: Prompt?, target: CardTarget?, terminalView: Boolean,
        holdForAgent: Boolean = false, displayedServer: String? = current?.id, terminal: TerminalFrame? = null,
        /** 2.2.15: the screen shown is the opening preview (prefetched text), not a fresh read. */
        preview: Boolean = false,
        /** 2.2.20: Steer: goes to a working agent now instead of waiting here until it is ready. */
        steer: Boolean = false,
        /** 2.2.15: Terminal view only: called once a typed answer ([ComposerRoute.ANSWERING]) was delivered. */
        terminalAnswered: (() -> Unit)? = null,
    ): ComposerRoute {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ComposerRoute.NONE
        // 2.2.20: as a message it would reach the agent's shell all the same.
        if (trimmed.startsWith("!") && com.billmongan.herdrdroid.herdr.BangCommands.runsInComposer(pane.agent) &&
            com.billmongan.herdrdroid.herdr.BangCommands.hidden(trimmed)) {
            flashNote(com.billmongan.herdrdroid.herdr.BangCommands.HIDDEN)
            return ComposerRoute.NONE
        }
        val question = confirmedComposerQuestion(liveQuestion, preview)
        if (terminalView) {
            // 2.2.15 (Bill: "I seem to have to hit enter myself on the virtual keyboard after hitting the blue
            // send button which just queues into the window"): with no confirmed question, Terminal view's Send is
            // the Chat view's send, the same per-agent typing, Enter and read-back ([sendMessage]); its own fresh
            // read still holds it for a dialog found there. The Terminal view keeps its own draft, so the Chat
            // view's message box is not touched.
            if (question == null && !holdForAgent) {
                if (refuseUnconfirmedSend(pane.id, trimmed)) return ComposerRoute.NONE
                if (!steer && sendWaits(pane)) return if (enqueue(pane.id, trimmed)) ComposerRoute.QUEUED else ComposerRoute.NONE
                sendMessage(pane, trimmed)
                if (!steer) handOver(pane)
                return ComposerRoute.SENT
            }
            if (refuseUnconfirmedSend(pane.id, trimmed)) return ComposerRoute.NONE
            // A confirmed question with a typed-answer row: typed into it as at the keyboard, never Enter (the
            // answer is Bill's to submit), and the note says so. An approval or a question without such a row
            // (or a Hermes pane not ready yet): never typed into, where a letter could pick an option; it waits
            // behind the question, as in Chat.
            // 2.2.15 (Bill, 2026-12-04: "I seem to have to hit enter myself on the virtual keyboard after hitting
            // the blue send button"; "make questions robust and answerable"): a confirmed question with a typed-answer
            // row is answered through the same guarded typed-answer path as the Chat view ([answerTyped]: each
            // harness's own write-in or Other sequence, the text read back, then one Enter), never typed without Enter.
            // An approval (Oh My Pi's "type to deny and steer") is never answered from here: typed text there denies
            // the tool, so the message waits behind it below, as the Terminal view did before.
            if (question != null && !holdForAgent && !question.ompApproval && composerTypedRow(question)) {
                if (holdsInFlightAnswer(pane.id, trimmed)) return ComposerRoute.ANSWERING
                val t = target ?: cardTarget(pane.id)
                val writeIn = composerClaudeWriteIn(question, preview)
                val asked = writeIn?.first ?: question
                val typed = writeIn?.second ?: composerTypedChoice(question)
                if (t != null && !answerInFlight(pane.id) && (writeIn != null || !question.recoveredClaudeAsk) &&
                    (typed != null || question.hermesTypedClarify)) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: Terminal view Send answers the open question's typed row")
                    val key = draftKey(current?.id.orEmpty(), pane.id)
                    composerAnswering[key] = trimmed
                    answerTyped(t, asked, typed, trimmed) {
                        composerAnswering.remove(key, trimmed)
                        terminalAnswered?.invoke()
                    }
                    return ComposerRoute.ANSWERING
                }
            }
            if (enqueue(pane.id, trimmed, behindQuestion = true, displayedPane = pane, displayedServer = displayedServer)) {
                return ComposerRoute.QUEUED
            }
            return ComposerRoute.NONE
        }
        // 2.2.15 (Codex's review 3): a second Send of the text the message box is already answering with
        // (still in flight) is the same answer, not a new message: never queued behind the question.
        val answeringKey = draftKey(current?.id.orEmpty(), pane.id)
        if (holdsInFlightAnswer(pane.id, trimmed)) return ComposerRoute.ANSWERING
        if (question != null && !holdForAgent && target != null && !answerInFlight(pane.id) &&
            !question.terminalReview && !question.recoveredClaudeAsk) {
            val typed = composerTypedChoice(question)
            if (typed != null || question.hermesTypedClarify) {
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${pane.id}: the message box answers the open question's typed row")
                composerAnswering[answeringKey] = trimmed
                answerTyped(target, question, typed, trimmed) {
                    composerAnswering.remove(answeringKey, trimmed)
                    if (composerDraft(pane.id).trim() == trimmed) clearComposerDraft(pane.id)
                }
                return ComposerRoute.ANSWERING
            }
        }
        if (question != null || holdForAgent) {
            // 2.2.8 (Codex's review 1): bound to the pane's occupant now; another one never gets it.
            if (enqueue(pane.id, trimmed, behindQuestion = true, displayedPane = pane, displayedServer = displayedServer)) {
                clearComposerDraft(pane.id)
                return ComposerRoute.QUEUED
            }
            return ComposerRoute.NONE
        }
        if (!steer && sendWaits(pane))
            return if (queueComposerWhenIdle(pane, trimmed, null, preview, displayedServer)) ComposerRoute.QUEUED else ComposerRoute.NONE
        sendFromComposer(pane, trimmed)
        if (!steer) handOver(pane)
        return ComposerRoute.SENT
    }

    /**
     * 2.2.20: Send puts the message in this app's queue because the agent is working, or because it goes behind
     * something else ([goesBehind]).
     */
    internal fun sendWaits(pane: Pane): Boolean = goesBehind(pane) ||
        (pane(pane.id) ?: pane).let { !it.agent.isNullOrBlank() && queueStatus(it) == Status.WORKING }

    /**
     * 2.2.20: a new message or "! command" for [pane] is queued because the link is down, or because something sent or
     * asked for before it still has to go there. Rows that only a tap can send don't count: this is a newer tap.
     */
    internal fun goesBehind(pane: Pane): Boolean =
        queued.any { it.serverId == current?.id && it.paneId == pane.id && !it.stuck } || settling(pane.id) || menuAhead(pane.id) ||
            linkDown && !(pane(pane.id) ?: pane).agent.isNullOrBlank()

    /** 2.2.17: wrap and dispatch [rawText] as a one-subagent task without mutating the draft when blocked or refused. */
    internal fun sendAsSubagent(
        pane: Pane?,
        rawText: String,
        liveQuestion: Prompt?,
        terminalView: Boolean,
        holdForAgent: Boolean = false,
        displayedServer: String? = current?.id,
        preview: Boolean = false,
        overlayBlocking: Boolean = false,
        clearTerminalDraft: (() -> Unit)? = null,
    ): ComposerRoute {
        if (pane == null) {
            flashNote("Wait for the pane to load before using Send as subagent.")
            return ComposerRoute.NONE
        }
        if (overlayBlocking) {
            flashNote("Close the open panel before using Send as subagent.")
            return ComposerRoute.NONE
        }
        val pendingAttach = uploading || attachedPath?.let { it.serverId == (displayedServer ?: current?.id) && it.paneId == pane.id } == true
        val why = com.billmongan.herdrdroid.herdr.SubagentTemplates.blockedReason(
            rawText,
            hasPendingAttachment = pendingAttach,
            isAgentPane = !pane.agent.isNullOrBlank(),
        )
        if (why != null) {
            flashNote(why)
            return ComposerRoute.NONE
        }
        val question = confirmedComposerQuestion(liveQuestion, preview)
        if (question != null && !holdForAgent &&
            (composerClaudeWriteIn(question, preview) != null || (!question.ompApproval && composerTypedRow(question)))
        ) {
            flashNote("Answer or dismiss the open question first before using Send as subagent.")
            return ComposerRoute.NONE
        }
        val wrapped = com.billmongan.herdrdroid.herdr.SubagentTemplates.wrap(pane.agent, rawText.trim())
        if (refuseUnconfirmedSend(pane.id, if (terminalView) null else rawText)) return ComposerRoute.NONE
        if (question == null && !holdForAgent && linkDown) {
            if (!enqueue(pane.id, wrapped)) return ComposerRoute.NONE
            if (terminalView) clearTerminalDraft?.invoke() else clearComposerDraft(pane.id)
            return ComposerRoute.QUEUED
        }
        if (question != null || holdForAgent) {
            if (enqueue(pane.id, wrapped, behindQuestion = true, displayedPane = pane, displayedServer = displayedServer)) {
                if (terminalView) clearTerminalDraft?.invoke() else clearComposerDraft(pane.id)
                return ComposerRoute.QUEUED
            }
            return ComposerRoute.NONE
        }
        if (!terminalView && pane.agent == "claude" && (preview || hasPendingQuestion(pane))) {
            val snapshot = rawText
            sendToFreshClaudeComposer(cardTarget(pane.id), wrapped) {
                if (displayedServer == current?.id && composerDraft(pane.id) == snapshot) clearComposerDraft(pane.id)
            }
            return ComposerRoute.SENT
        }
        if (terminalView) {
            sendMessage(pane, wrapped)
            handOver(pane)
            clearTerminalDraft?.invoke()
            return ComposerRoute.SENT
        }
        sendFromComposer(pane, wrapped, recoveryText = rawText)
        handOver(pane)
        return ComposerRoute.SENT
    }

    internal fun confirmedComposerQuestion(liveQuestion: Prompt?, preview: Boolean): Prompt? =
        confirmedComposerPrompt(liveQuestion, preview)

    internal fun composerClaudeWriteIn(questionCard: Prompt?, preview: Boolean): Pair<Prompt, Choice>? =
        composerClaudeWriteInChoice(questionCard, preview)

        /**
     * 2.2.15: The message waits for the pane to go idle; it also waits behind a question only when
     * [confirmedComposerQuestion] confirms one. A blocked status with no dialog on the fresh read
     * ([staleNeedsYouScreen]) does not hold it: the idle queue's own drain reads that.
     */
    internal fun queueComposerWhenIdle(pane: Pane, text: String, liveQuestion: Prompt?, preview: Boolean,
        displayedServer: String? = current?.id): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        // PR #31 review 2: the same in-flight hold as Send: the answer already going is never queued a second time.
        if (holdsInFlightAnswer(pane.id, trimmed)) return false
        val behindQuestion = confirmedComposerQuestion(liveQuestion, preview) != null
        if (!enqueue(pane.id, trimmed, behindQuestion = behindQuestion, displayedPane = pane, displayedServer = displayedServer)) return false
        clearComposerDraft(pane.id)
        return true
    }

    /** An explicit clear (or the text moved to the idle queue): gone from the box and the phone. */
    fun clearComposerDraft(paneId: String) {
        val sid = current?.id.orEmpty()
        composerDrafts.remove(draftKey(sid, paneId))
        draftsInFlight.remove(draftKey(sid, paneId))
        draftsInFlightWire.remove(draftKey(sid, paneId))
        saveDrafts()
    }

    internal fun saveDrafts() {
        draftSave?.cancel()
        // 2.2.20: messages still waiting are kept with the drafts, so if Android ends the app they come back in the message box.
        val snapshot = (unsentTexts() + queued.map { draftKey(it.serverId, it.paneId) to it.text })
            .filterNot { (_, text) -> com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(text) }
            .groupBy({ it.first }, { it.second }).mapValues { (_, texts) -> texts.joinToString("\n") }
            .let { waiting -> composerDrafts + waiting.mapValues { (key, text) -> listOfNotNull(text, composerDrafts[key]).joinToString("\n") } }
        val paths = heldPaths()
        draftSave = viewModelScope.launch(Dispatchers.IO) {
            delay(300)
            runCatching {
                if (snapshot.isEmpty() && paths.isEmpty()) { draftStore.edit().remove("sealed").apply(); return@runCatching }
                storeDrafts(org.json.JSONObject().put("at", System.currentTimeMillis()).put("drafts", org.json.JSONObject(snapshot)).put("paths", org.json.JSONArray(paths)))
            }
        }
    }

    private fun storeDrafts(json: org.json.JSONObject) {
        val sealed = DraftSeal.seal(json.toString().toByteArray())
        draftStore.edit().putString("sealed", android.util.Base64.encodeToString(sealed, android.util.Base64.NO_WRAP)).apply()
    }

    /** 2.2.20: the panes, by draft key, whose secret's path still waits to be sent. Only the pane is kept, never the path. */
    private fun heldPaths(): List<String> =
        pendingSends.filter { (it.waiting || it.awaitingLink) && com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(it.text) }.map { draftKey(it.serverId.orEmpty(), it.paneId) }.distinct()

    /** The held messages and those not confirmed, by draft key, as they were typed; never a secret's path. */
    private fun unsentTexts(): List<Pair<String, String>> = pendingSends.filter { it.removable && it.bound?.restoreDraft != false }.map { p ->
        val key = draftKey(p.serverId.orEmpty(), p.paneId)
        key to (draftsInFlight[key]?.takeIf { ownFlight(p) } ?: p.text)
    }

    private fun loadDrafts() {
        runCatching {
            val b64 = draftStore.getString("sealed", null) ?: return
            val json = org.json.JSONObject(String(DraftSeal.open(android.util.Base64.decode(b64, android.util.Base64.NO_WRAP))))
            if (System.currentTimeMillis() - json.optLong("at") > DRAFT_KEEP_MS) { draftStore.edit().remove("sealed").apply(); return }
            val d = json.optJSONObject("drafts") ?: return
            d.keys().forEach { k -> d.optString(k).takeIf { it.isNotEmpty() }?.let { composerDrafts[k] = it } }
            val paths = json.optJSONArray("paths")?.takeIf { it.length() > 0 } ?: return
            json.remove("paths")
            storeDrafts(json)
            sendNotices = sendNotices + List(paths.length()) { paths.getString(it) }.map { SendNotice(it.substringBefore('|'), it.substringAfter('|'), SECRET_PATH_LOST) }
        }
    }

    private val SECRET_PATH_LOST get() = "The app closed while the path of your secret waited to be sent, so it may not have been sent. Check the chat. The file is in ~/.herdrdroid/secrets on the computer."

    /** How long unsent drafts are kept on the phone after the app last saved them. */
    private val DRAFT_KEEP_MS = 6 * 60 * 60_000L

    init {
        loadDrafts()
        viewModelScope.launch { var first = true; snapshotFlow { unsentTexts() to heldPaths() }.collect { if (first) first = false else saveDrafts() } }
    }

    fun neighbor(paneId: String, step: Int): String? = neighborPaneId(panes, paneId, step)

    // -- Files ------------------------------------------------------------------------------------

    suspend fun listDir(path: String): Result<List<DirEntry>> = RemoteFileActions.listDir(herdr, path)

    fun openFiles(path: String) { screen = Screen.Files(path, screen) }

    fun uploadInto(dir: String, uri: Uri, done: (Result<String>) -> Unit) =
        RemoteFileActions.uploadInto(viewModelScope, getApplication(), { herdr }, dir, uri, done)

    fun makeFolder(dir: String, name: String, done: (Result<String>) -> Unit) =
        RemoteFileActions.makeFolder(viewModelScope, { herdr }, dir, name, done)

    fun renameFile(path: String, name: String, done: (Result<String>) -> Unit) =
        RemoteFileActions.renameFile(viewModelScope, { herdr }, path, name, done)

    fun recycleFile(path: String, done: (Result<String>) -> Unit) =
        RemoteFileActions.recycleFile(viewModelScope, { herdr }, path, done)

    internal fun cogloadHerdr() = herdr

    /**
     * 2.2.8: everything this view model started that its scope doesn't own: the reconnect, the
     * other servers' watcher and their connections, Hermes's chat, and the two process-wide
     * listeners (left alone when a newer view model already holds them).
     */
    override fun onCleared() {
        // 2.2.8 (Bill: "be more robust about managing and closing stale connections"): every
        // connection the app holds is closed when it goes: the open server's, the one kept from a
        // moment ago, one still signing in, and the watcher's (whose loop stops too). The groundwork
        // lane adds the reconnect, the network recheck, Hermes's chat, the updater and the listener.
        reconnectJob?.cancel()
        networkRecheck?.cancel()
        ssh?.close()
        parked?.ssh?.close()
        parked = null
        connectingSsh?.close()
        fleet?.stop()
        fleet = null
        stopHermesGatewayObserver()
        stopHermesPromptWatch()
        clearHermesPromptNotifications()
        hermes?.close()
        updates.release()
        if (com.billmongan.herdrdroid.diag.NetworkWatch.listener === networkListener) com.billmongan.herdrdroid.diag.NetworkWatch.listener = null
        super.onCleared()
    }
}
