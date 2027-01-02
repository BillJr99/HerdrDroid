package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.LogQuestionState
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.StructuredQuestions
import com.billmongan.herdrdroid.herdr.StructuredStepIdentity
import com.billmongan.herdrdroid.herdr.liveStep
import com.billmongan.herdrdroid.herdr.stepIdentities
import com.billmongan.herdrdroid.herdr.stepIdentity

/**
 * 2.3.7 slice 1: connects [StructuredQuestions] to the open pane's live session log (and Claude's
 * isolated ask-tail cache) so cards show words from the agent's own record when available, while
 * keeping screen fallback when the log is missing or unreadable.
 */
internal fun AppViewModel.logQuestionState(serverId: String?, paneId: String, agent: String?): LogQuestionState {
    if (!StructuredQuestions.isStructuredAgent(agent)) return LogQuestionState.Unavailable
    fun tail(ask: com.billmongan.herdrdroid.herdr.LoggedAsk): LogQuestionState.Open {
        val id = (serverId ?: current?.id)?.let { claudeAskTail.entries[it to paneId]?.callId }?.takeIf { it.isNotBlank() }
        val question = StructuredQuestions.fromClaudeAsk(id ?: "tail:$paneId", ask, open = true)
        return LogQuestionState.Open(question.copy(realCallId = id != null), atSessionEnd = true)
    }
    val isOpenPane = serverId == current?.id && transcriptPane == paneId
    if (isOpenPane) {
        val logReadable = transcriptState == TranscriptMode.ON && !transcriptSaved && !transcriptGaveUp &&
            liveSession(paneId)?.herdrStale != true
        if (logReadable) {
            val state = StructuredQuestions.fromItems(agent, liveItems)
            if (state is LogQuestionState.Open) return state
            // If the chat cursor has not caught up with a newly-opened Claude AskUserQuestion yet,
            // fall back to the isolated ask-tail read when the log has no newer answered call.
            if (agent.equals("claude", true) && (state as? LogQuestionState.Clear)?.lastAnswered == null) {
                cachedClaudeAskTail(serverId, paneId)?.let { ask ->
                    return tail(ask)
                }
            }
            return state
        }
    }
    if (agent.equals("claude", true)) {
        cachedClaudeAskTail(serverId, paneId)?.let { ask ->
            return tail(ask)
        }
    }
    return LogQuestionState.Unavailable
}

/**
 * 2.3.10: the identity of the one step the live [prompt] shows, when the call is real, the pane's
 * session is verified and nonblank, and the step can be told apart. Two identical steps are only
 * told apart by the styled current tab; with no marked tab an ambiguous question has no identity.
 */
internal fun AppViewModel.structuredStepIdentity(serverId: String?, paneId: String, prompt: Prompt): StructuredStepIdentity? {
    val server = serverId ?: return null
    val pane = paneOn(server, paneId) ?: return null
    val state = logQuestionState(server, paneId, pane.agent) as? LogQuestionState.Open ?: return null
    val step = state.question.liveStep(prompt) ?: return null
    return state.question.stepIdentity(server, pane, step)
}

/** Every stagable step of this pane's open call, or empty when there is no real verified call. */
internal fun AppViewModel.structuredCallIdentities(serverId: String?, paneId: String): List<StructuredStepIdentity> {
    val server = serverId ?: return emptyList()
    val pane = paneOn(server, paneId) ?: return emptyList()
    val state = logQuestionState(server, paneId, pane.agent) as? LogQuestionState.Open ?: return emptyList()
    return state.question.stepIdentities(server, pane)
}

/** Applies the pane's structured log state (Points 2, 4, 5, 6) onto a screen-parsed [card]. */
internal fun AppViewModel.applyStructuredCard(
    serverId: String?,
    paneId: String,
    pane: Pane,
    card: Prompt?,
    blocked: Boolean,
    screen: String? = null,
): Prompt? {
    val state = logQuestionState(serverId, paneId, pane.agent)
    return StructuredQuestions.resolve(card, state, pane.agent, blocked, screen)?.forCard()
}

/**
 * Point 3 + M1/M2: returns a log-backed Checking card when a single-step open question call exists
 * in the session log while the terminal screen is temporarily unreadable, provided the pane is
 * waiting (NEEDS_YOU) or the open call is the last item of the session.
 */
internal fun AppViewModel.structuredCheckingCard(paneId: String, screenVisible: Boolean = false): Prompt? {
    val pane = pane(paneId) ?: return null
    val state = logQuestionState(current?.id, paneId, pane.agent) as? LogQuestionState.Open ?: return null
    val status = shownStatus(pane)
    // An acknowledged async picker stays open while Codex runs subsequent tools.
    // A later user reply closes it in fromItems. Never let a log replace a live dialog.
    val queued = state.queued && (status == Status.WORKING || status == Status.NEEDS_YOU)
    if (!queued && (screenVisible || status != Status.NEEDS_YOU && !state.atSessionEnd)) return null
    return StructuredQuestions.toCheckingCard(state.question, pane.agent)?.forCard()
}
