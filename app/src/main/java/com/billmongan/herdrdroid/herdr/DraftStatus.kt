package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user, 2026-12-04: "Also have a status color in the provider list for when a agent had something in its
 * draft pane"). Whether [agent]'s input box on [styled] (a read with its styles, as [paneDraftOf] needs them) holds
 * text typed at the computer and not sent. The same reader as the chat's draft card: a placeholder, Claude's faint
 * suggestion, Oh My Pi's suggestion or an empty prompt is not a draft, and a screen with a question or approval open
 * is not read for one.
 */
internal fun hasUnsentDraft(styled: String, agent: String?): Boolean {
    if (agent.isNullOrBlank() || styled.isBlank()) return false
    // Without styles a faint suggestion can't be told from typed text: no Draft rather than a false one.
    if ('\u001B' !in styled) return false
    if (hasRealDialogSignal(styled, agent)) return false
    if (detectPrompt(forPhone(styled), false, agent) != null) return false
    return paneDraftOf(styled, agent)?.text?.isNotBlank() == true
}

/** The panes of [peeks] whose input box holds a draft ([hasUnsentDraft]); [agentOf] names each pane's agent. */
internal fun draftPanes(peeks: Map<String, Peek>, agentOf: (String) -> String?): Set<String> =
    peeks.filter { (id, peek) -> hasUnsentDraft(peek.styled, agentOf(id)) }.keys

/** The status a list row shows: Draft, for an idle or finished agent with text waiting in its box; else the agent's own. */
internal fun showsDraft(status: Status, draft: Boolean): Boolean =
    draft && (status == Status.IDLE || status == Status.DONE)

/**
 * 2.2.17: a pane's Draft flag is dropped when its status changes (a working pane has no unsent
 * draft, and a stale flag from before the submit would otherwise show again when the pane returns
 * to idle). The caller re-peeks every pane that lost its flag on the next pass, so a real draft
 * comes back and an empty box stays cleared. A pane that did not change and is idle or done keeps
 * its flag.
 */
internal fun draftsAfterPaneUpdate(
    prev: Set<String>,
    oldStatus: Map<String, Status>,
    newStatus: Map<String, Status>,
): Set<String> = prev.filter { id ->
    val now = newStatus[id]
    now != null && now == oldStatus[id] && (now == Status.IDLE || now == Status.DONE)
}.toSet()
