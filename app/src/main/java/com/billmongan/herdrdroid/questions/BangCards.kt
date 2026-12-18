package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangRequest
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.CommandTab
import com.billmongan.herdrdroid.herdr.runInCommandTab
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.Redact

/*
 * 2.2.15 (Bill, 2026-12-04: "when an agent asks to run a command with ! Herdrdroid catches it and asks for approval via
 * a question card and sends it into chat"): the "!" command cards, by server and pane. A pane's cards come from the
 * newest read of its chat ([BangCardStore.seen]); a command run or dismissed is never shown again for that pane
 * (dedupe by pane and command text), so a card shows once. Nothing here runs anything by itself: only a tap on
 * Approve ([runBangCommand]) types, one command per tap, through the guarded pane write.
 */

/** One "!" command an agent asked you to run, in [pane] as it was when the request was read (its occupant). */
internal data class BangCard(
    val serverId: String,
    val pane: Pane,
    val request: BangRequest,
    val seenAt: Long,
) {
    val paneId: String get() = pane.id
    val agent: String? get() = pane.agent
    val agentName: String get() = pane.agentName

    /** [live] is still the same agent session in the same terminal as when the request was read. */
    fun sameOccupant(live: Pane): Boolean = QuestionsAggregator.sameOccupant(pane, live)

    val key = "$serverId|$paneId|" + sha256Hex(request.command.toByteArray())
    val composer: Boolean get() = request.sendText != null && BangCommands.runsInComposer(agent)
    val runnable: Boolean get() = BangCommands.valid(request.command) && (composer || !request.explicitBang)
    val where: String get() = when {
        !runnable -> "Copy only"
        composer -> "! in the composer"
        else -> "New terminal in ${Redact.text(pane.cwd)}"
    }
    val displayed: String get() = (if (request.explicitBang) "! " else "") + request.command

    // The manual sheet shows the original input. Proposal cards show only this preview.
    val preview = Redact.text(displayed)
    val masked get() = preview != displayed

    /** The card's heading. */
    val title: String get() = "$agentName asks you to run a command"
}

internal class BangCardStore {
    var output by mutableStateOf<CommandTab?>(null)
    /** The open cards, oldest first. */
    var cards by mutableStateOf<List<BangCard>>(emptyList())
        private set
    /** Why a card's last Approve typed nothing, by card key. */
    var notes by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** Cards whose Approve is on its way (a second tap does nothing). */
    var sending by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Cards run or dismissed: never shown again (by server, pane and command). */
    private val settled = HashSet<String>()

    /**
     * The newest read of [paneId]'s chat: [found] are the requests in its newest turn while the agent is idle with no
     * question open (an empty list otherwise). The pane's cards become exactly those not yet run or dismissed; a card
     * already shown keeps its first-seen time (while the pane holds the same occupant).
     */
    fun seen(serverId: String, pane: Pane, found: List<BangRequest>, now: Long) {
        val paneId = pane.id
        val mine = cards.filter { it.serverId == serverId && it.paneId == paneId }
        val before = mine.associateBy { it.key }
        val fresh = found.map { BangCard(serverId, pane, it, now) }
            .filter { it.key !in settled }
            .map { c -> before[c.key]?.takeIf { it.sameOccupant(pane) }?.let { c.copy(seenAt = it.seenAt) } ?: c }
        if (fresh == mine) return
        val gone = mine.map { it.key }.toSet() - fresh.map { it.key }.toSet()
        cards = cards.filterNot { it.serverId == serverId && it.paneId == paneId } + fresh
        if (gone.isNotEmpty()) notes = notes - gone
    }

    /**
     * The pane changed status while its chat was not open (the agent took another turn, or a question came and went):
     * its cards may be stale, so they go until its chat is read again.
     */
    fun dropPane(serverId: String, paneId: String) {
        val gone = cards.filter { it.serverId == serverId && it.paneId == paneId }
        if (gone.isEmpty()) return
        cards = cards - gone.toSet()
        notes = notes - gone.map { it.key }.toSet()
    }

    /** Run (it went, or may have) or dismissed: the card goes for good. */
    fun settle(card: BangCard) {
        settled += card.key
        cards = cards.filterNot { it.key == card.key }
        notes = notes - card.key
        sending = sending - card.key
    }

    fun note(card: BangCard, text: String?) {
        notes = if (text == null) notes - card.key else notes + (card.key to text)
    }

    /** False when an Approve for [card] is already on its way. */
    fun beginSend(card: BangCard): Boolean {
        if (card.key in sending) return false
        sending = sending + card.key
        return true
    }

    fun endSend(card: BangCard) { sending = sending - card.key }

    fun isSettled(card: BangCard): Boolean = card.key in settled

    fun clear() {
        output = null
        cards = emptyList(); notes = emptyMap(); sending = emptySet(); settled.clear()
    }
}

/** The idle statuses a "!" card shows in. */
private fun Status.idle() = this == Status.IDLE || this == Status.DONE

/**
 * The cards the Questions view and the drawer badge count: on the open server, for a pane that is still there with
 * the same agent and idle (a pane that went back to work, or was closed, shows none).
 */
internal fun AppViewModel.bangCardsShown(): List<BangCard> {
    val server = current?.id ?: return emptyList()
    val cards = bangCards.cards.filter { it.serverId == server }
    if (cards.isEmpty()) return emptyList()
    val panes = sessions().filter { it.server.id == server }.associateBy { it.pane.id }
    return cards.filter { c -> panes[c.paneId]?.let { s -> s.status.idle() && !s.pane.isProbe && c.sameOccupant(s.pane) } == true }
}

/** 2.2.19: what the app says once a "!" command went: it ran on screen, or it went but the screen did not show it yet. */
internal fun bangSentNote(why: Herdr.BangSend?, agentName: String): String =
    if (why == Herdr.BangSend.UNCONFIRMED) "Sent to $agentName, but its screen does not show the command yet. Check the chat before running it again."
    else "Ran in $agentName's shell mode."

/** What the card says when Approve typed nothing. */
internal fun bangRefusal(result: AppViewModel.LoginResult, why: Herdr.BangSend?, agentName: String): String = when {
    result == AppViewModel.LoginResult.BUSY -> "Not sent: the app is still sending to this pane. Try again in a moment."
    why == Herdr.BangSend.DRAFT -> "Not sent: $agentName's input box has text in it. Send or clear that first, then tap Approve again."
    why == Herdr.BangSend.NOT_IDLE -> "Not sent: $agentName is working or showing a question. Tap Approve again once it is idle."
    why == Herdr.BangSend.HELPER_VIEW -> "Not sent: Claude Code is showing a helper's view, not the main session; switch it back to main in Terminal first."
    why == Herdr.BangSend.NO_SHELL_MODE -> "Not sent: $agentName did not show its shell mode after the ! key, so the command was not typed. Clear any ! left in its input box in Terminal, then try again."
    else -> "Not sent: the pane could not be checked, or a message to it is still waiting in the app. Nothing was typed."
}

/**
 * Approve: the card's one composer message ("! " and the command) into its agent's pane, with Enter, only through
 * the guarded write (the app in front, the pane open in Chat or the Questions view with the same occupant, no draft
 * of yours in the app) and only when a fresh read shows the agent idle with its own input box empty
 * ([Herdr.submitBangCommand]). Not sent: the card stays and says why. Sent, or perhaps sent: the card goes and is
 * never typed again.
 */
internal fun AppViewModel.runBangCommand(card: BangCard, onDone: (AppViewModel.LoginResult) -> Unit = {}) {
    if (card.masked || !card.runnable || bangCards.isSettled(card) || card !in bangCards.cards) return onDone(AppViewModel.LoginResult.NOT_SENT)
    if (card.serverId != current?.id) {
        bangCards.note(card, "Not sent: this pane is on another server. Open it there.")
        return onDone(AppViewModel.LoginResult.NOT_SENT)
    }
    val target = (cardTarget(card.paneId) ?: questionsCardTarget(card.paneId))
    if (target != null && !card.sameOccupant(target.pane)) {
        // Another agent or session took the pane since the request was read: never typed there.
        bangCards.settle(card)
        return onDone(AppViewModel.LoginResult.NOT_SENT)
    }
    if (target == null) {
        bangCards.note(card, "Not sent: open ${card.agentName}'s chat to run it there.")
        return onDone(AppViewModel.LoginResult.NOT_SENT)
    }
    if (!bangCards.beginSend(card)) return onDone(AppViewModel.LoginResult.BUSY)
    bangCards.note(card, null)
    dispatchCommand(card, target, null, onDone)
}

/** The sheet takes its server, connection and visit from the pane that opened it. */
internal fun AppViewModel.runSheetCommand(origin: AppViewModel.CardTarget, card: BangCard,
    onDone: (AppViewModel.LoginResult) -> Unit) {
    if (origin.server != card.serverId || !card.runnable || card.request.explicitBang)
        return onDone(AppViewModel.LoginResult.NOT_SENT)
    dispatchCommand(card, origin.copy(pane = card.pane), origin, onDone)
}

private fun AppViewModel.dispatchCommand(card: BangCard, target: AppViewModel.CardTarget,
    origin: AppViewModel.CardTarget?, onDone: (AppViewModel.LoginResult) -> Unit) {
    // 2.2.20: it never passes what was sent to the pane before it; its queued row takes over from the card.
    if (card.composer && goesBehind(target.pane)) {
        val queued = queueCommand(target.pane, checkNotNull(card.request.sendText))
        if (origin == null) { bangCards.endSend(card); if (queued) bangCards.settle(card) }
        return onDone(if (queued) AppViewModel.LoginResult.SENT else AppViewModel.LoginResult.NOT_SENT)
    }
    var why: Herdr.BangSend? = null
    var tab: CommandTab? = null
    runGuardedPaneWrite(target, { result ->
        if (origin == null) bangCards.endSend(card)
        val sent = result == AppViewModel.LoginResult.SENT
        if (sent || result == AppViewModel.LoginResult.MAYBE_SENT) {
            if (origin == null) bangCards.settle(card)
            val outcome = if (sent) "submitted" else "uncertain"
            val destination = if (card.composer) "composer" else "terminal"
            DiagLog.log("command", "$outcome ${card.paneId} $destination")
            if (sent && tab != null) {
                bangCards.output = tab
                flashNote("Command tab ${tab?.tab}")
            } else if (sent) flashNote(bangSentNote(why, card.agentName))
            else flashNote("The command may have run. Check the pane before trying again.")
        } else {
            val note = bangRefusal(result, why, card.agentName)
            if (origin == null) bangCards.note(card, note) else flashNote(note)
        }
        onDone(result)
    }, commandOrigin = origin) { t, allowed ->
        fun current() = allowed() && (origin != null || card in bangCards.cards) &&
            t.pane.status == card.pane.status && !t.pane.stale && !t.pane.isProbe
        if (!current()) return@runGuardedPaneWrite false
        if (card.composer) {
            why = t.client.submitBangCommand(t.pane, checkNotNull(card.request.sendText), t.connection, ::current)
            why == Herdr.BangSend.SENT || why == Herdr.BangSend.UNCONFIRMED
        } else {
            tab = t.client.runInCommandTab(t.server, t.pane, card.request.command, t.connection, tmpScriptBytes(), ::current)
            tab != null
        }
    }
}

/** 2.2.17: route a manually typed "! <cmd>" draft in Chat through [Herdr.submitBangCommand]. */
internal fun runTypedBangCommand(vm: AppViewModel, pane: Pane, text: String, onSent: () -> Unit = {}) {
    // 2.2.20: queued like any message with no link or behind what was sent before it; it runs through this same guarded write.
    if (vm.goesBehind(pane)) {
        if (vm.queueCommand(pane, text)) onSent()
        return
    }
    val target = vm.cardTarget(pane.id)
    if (target == null) {
        vm.flashNote("Not sent: open ${pane.agentName}'s chat to run it there.")
        return
    }
    var why: Herdr.BangSend? = null
    val draftSnapshot = vm.composerDraft(pane.id)
    vm.runGuardedPaneWrite(target, { result ->
        when (result) {
            AppViewModel.LoginResult.SENT -> {
                onSent()
                DiagLog.log("command", "submitted ${pane.id} composer")
                vm.flashNote(bangSentNote(why, pane.agentName))
            }
            AppViewModel.LoginResult.MAYBE_SENT -> {
                onSent()
                vm.flashNote("The command may have gone to ${pane.agentName}. Check the chat before running it again.")
            }
            else -> vm.flashNote(bangRefusal(result, why, pane.agentName))
        }
    }, expectedDraft = draftSnapshot) { t, allowed ->
        val r = t.client.submitBangCommand(t.pane, text, t.connection, allowed)
        why = r
        r == Herdr.BangSend.SENT || r == Herdr.BangSend.UNCONFIRMED
    }
}
