package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.LogQuestionState
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.StructuredStepIdentity
import com.billmongan.herdrdroid.herdr.stepIdentities

/** A choice drafted locally for a later step of one structured call. Nothing is sent with it. */
data class StructuredStepDraft(val identity: StructuredStepIdentity, val choice: Choice)

/** One known step of the open call, drawn under the live card so later answers can be prepared. */
data class StructuredStepDraftRow(
    val identity: StructuredStepIdentity,
    val question: String,
    val options: List<Choice>,
    val draft: StructuredStepDraft?,
    val live: Boolean,
)

internal fun AppViewModel.saveStructuredStepDraft(identity: StructuredStepIdentity, choice: Choice) {
    structuredStepDrafts[identity] = StructuredStepDraft(identity, choice)
}

/**
 * The steps of this pane's open call, oldest first, with any local draft and whether the live dialog
 * is on that step now. Read-only, so it is safe during composition.
 */
fun AppViewModel.structuredStepDraftRows(serverId: String?, paneId: String, prompt: Prompt?): List<StructuredStepDraftRow> {
    val server = serverId ?: return emptyList()
    val pane = paneOn(server, paneId) ?: return emptyList()
    val state = logQuestionState(server, paneId, pane.agent) as? LogQuestionState.Open ?: return emptyList()
    val valid = state.question.stepIdentities(server, pane)
    if (valid.isEmpty()) return emptyList()
    val live = prompt?.let { p -> structuredStepIdentity(server, paneId, p) }
    return valid.sortedBy { id -> id.step }.map { id ->
        val st = state.question.steps[id.step]
        StructuredStepDraftRow(id, st.question,
            st.options.mapIndexed { i, o -> Choice(o.label, (i + 1).toString(), pressEnter = false, description = o.note) },
            structuredStepDrafts[id], id == live)
    }
}

/** Drops drafts whose call or session on this pane was replaced. Called outside composition. */
internal fun AppViewModel.pruneStructuredStepDrafts(serverId: String?, paneId: String) {
    val server = serverId ?: return
    val valid = structuredCallIdentities(server, paneId).toHashSet()
    if (valid.isEmpty()) return
    structuredStepDrafts.keys
        .filter { it.server == server && it.pane == paneId && it !in valid }
        .forEach(structuredStepDrafts::remove)
}

/**
 * Sends a drafted choice only when the live dialog is showing that exact step. [live] is the prompt
 * the Questions entry is showing and [target] its bound answer target, so a stale draft can never be
 * sent to a replacement call, session or pane. The tap itself is the explicit user action.
 */
internal fun AppViewModel.sendStructuredStepDraft(
    serverId: String?,
    paneId: String,
    identity: StructuredStepIdentity,
    live: Prompt?,
    target: AppViewModel.CardTarget?,
    feedback: (String) -> Unit,
): Boolean {
    val server = serverId ?: return false
    val draft = structuredStepDrafts[identity] ?: return false
    val current = live?.let { structuredStepIdentity(server, paneId, it) }
    if (current != identity) {
        feedback("That question step is not on screen now.")
        return false
    }
    val dest = target ?: cardTarget(paneId)
    if (dest == null || dest.server != server || dest.pane.id != paneId) {
        feedback("That draft belongs to another pane or server.")
        return false
    }
    // The draft stays until the existing answer lifecycle confirms delivery. A refusal, hold or
    // replacement keeps it, so the user can retry; a newer edit of the same step survives.
    giveAnswer(HeldAnswer(server, dest.pane, live, AnswerAct.Pick(draft.choice), draft.choice.label,
        fromQuestions = true, feedback = feedback, delivered = { completeStructuredStepDraft(identity, draft) }))
    return true
}

/** Drops the draft only when it is still the one this send used. */
internal fun AppViewModel.completeStructuredStepDraft(identity: StructuredStepIdentity, draft: StructuredStepDraft) {
    if (structuredStepDrafts[identity] == draft) structuredStepDrafts.remove(identity)
}
