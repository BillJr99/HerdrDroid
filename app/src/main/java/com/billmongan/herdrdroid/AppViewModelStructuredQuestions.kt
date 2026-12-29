package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.LogQuestionState
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.StructuredQuestions

/**
 * 2.3.7 slice 1: connects [StructuredQuestions] to the open pane's live session log (and Claude's
 * isolated ask-tail cache) so cards show words from the agent's own record when available, while
 * keeping screen fallback when the log is missing or unreadable.
 */
internal fun AppViewModel.logQuestionState(serverId: String?, paneId: String, agent: String?): LogQuestionState {
    if (!StructuredQuestions.isStructuredAgent(agent)) return LogQuestionState.Unavailable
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
                    return LogQuestionState.Open(
                        StructuredQuestions.fromClaudeAsk("tail:$paneId", ask, open = true),
                        atSessionEnd = true,
                    )
                }
            }
            return state
        }
    }
    if (agent.equals("claude", true)) {
        cachedClaudeAskTail(serverId, paneId)?.let { ask ->
            return LogQuestionState.Open(
                StructuredQuestions.fromClaudeAsk("tail:$paneId", ask, open = true),
                atSessionEnd = true,
            )
        }
    }
    return LogQuestionState.Unavailable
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
internal fun AppViewModel.structuredStepIdentity(serverId: String?, paneId: String, prompt: Prompt): com.billmongan.herdrdroid.herdr.StructuredStepIdentity? {
    val server = serverId ?: return null
    val pane = paneOn(server, paneId) ?: return null
    val state = logQuestionState(server, paneId, pane.agent) as? com.billmongan.herdrdroid.herdr.LogQuestionState.Open ?: return null
    val step = state.question.steps.indexOfFirst { it.question == prompt.question }.takeIf { it >= 0 } ?: return null
    return state.question.stepIdentity(server, pane, step)?.takeIf { state.question.stepMatchesLive(step, prompt) }
}

internal fun AppViewModel.structuredCheckingCard(paneId: String): Prompt? {
    val pane = pane(paneId) ?: return null
    val state = logQuestionState(current?.id, paneId, pane.agent) as? LogQuestionState.Open ?: return null
    val blocked = shownStatus(pane) == Status.NEEDS_YOU
    if (!blocked && !state.atSessionEnd) return null
    return StructuredQuestions.toCheckingCard(state.question, pane.agent)?.forCard()
}
