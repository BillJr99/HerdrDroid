package com.billmongan.herdrdroid.herdr

/*
 * 2.3.0 (the user: two agents "had questions that didn't render"): a pane herdr calls blocked is never silent. After
 * [UNREAD_AFTER_MS] with no question read, one card says so, with the terminal a tap away: not for a status known to be
 * stale ([isStaleBlockedStatus]) and not while the agent is visibly working, except Grok, whose question may be in
 * another of its sessions ([GrokDashboard]).
 */

internal const val UNREAD_AFTER_MS = 5_000L

internal const val GROK_ELSEWHERE = "Grok has a question in another of its sessions"

/** The agent's own running marks on [screen], with no dialog drawn: it works, it doesn't wait. */
internal fun visiblyWorking(agent: String?, screen: String): Boolean =
    !com.billmongan.herdrdroid.ui.ChatFallback.promptLike(screen, agent) &&
        (composerFooterSaysWorking(screen, agent) || agentWorking(Status.NEEDS_YOU, screen))

/** The card for a blocked pane whose [screen] (null when unread) gave no question; null when none is due. */
internal fun unreadWaitingCard(agent: String, agentId: String?, screen: String?): Prompt? = when {
    screen != null && isStaleBlockedStatus(agentId, Status.NEEDS_YOU, screen) -> null
    screen != null && agentId.equals("muse", true) && museWentOn(screen) != null -> null
    screen != null && agentId.equals("omp", true) && ompWentOn(screen) != null -> null
    agentId.equals("grok", true) && !screen.isNullOrBlank() && !GrokDashboard.asks(stripAnsi(screen)) ->
        Prompt(GROK_ELSEWHERE, emptyList(), terminalReview = true, unreadQuestion = true, grokElsewhere = true,
            region = listOf(GROK_ELSEWHERE))
    screen != null && visiblyWorking(agentId, screen) -> null
    else -> terminalReviewFallback(agent, screen)
}
