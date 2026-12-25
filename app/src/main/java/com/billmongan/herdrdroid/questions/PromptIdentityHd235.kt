package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.GatewayPrompt

/*
 * hd235: one question is one count and one card.
 *
 * A messaging prompt from Hermes reaches the app through two independent reads of the same gateway: the pane's own
 * chat ([HermesPromptCard], which may carry the whole prompt and so its answer path) and the gateway snapshot
 * ([GatewayPrompt]). Both are keyed by session and prompt id, so counting them side by side counted one question
 * twice, and showed it as two cards in Waiting on you, the bar, the drawer badge, the tile, the notification and
 * Summary.
 *
 * Identity: same server and same prompt id when both copies have one. Where a screen shows no id (a summary that
 * names only its words), the same kind and the same words with white space folded, on the same server. Two real
 * questions stay two even with equal words, because their ids differ. The copy that answers best wins a tie: an
 * id-bearing gateway prompt first, then a card carrying the whole prompt.
 */

/** One waiting prompt, from whichever source produced it, normalized so copies can be compared. */
internal data class PromptWait(
    val serverId: String,
    /** The conversation and prompt id when this source has them; null for a words-only summary. */
    val sessionId: String? = null,
    val promptId: String? = null,
    /** "approval" or "clarify", so two words-only summaries of different kinds do not collapse. */
    val kind: String = "",
    /** What the screen says, used for identity only when there are no ids. */
    val words: String = "",
    /** True when answering goes through this copy. */
    val answerable: Boolean = false,
)

private fun fold(words: String): String = words.trim().lowercase().replace(Regex("\\s+"), " ")

/** One entry per identity, keeping the copy that answers best. */
internal fun distinctWaits(copies: List<PromptWait>): List<PromptWait> {
    fun key(w: PromptWait): String =
        if (w.sessionId != null && w.promptId != null) "id\u0000${w.serverId}\u0000${w.sessionId}\u0000${w.promptId}"
        else "words\u0000${w.serverId}\u0000${w.kind}\u0000${fold(w.words)}"
    val out = LinkedHashMap<String, PromptWait>()
    for (copy in copies) {
        val k = key(copy)
        val best = out[k]
        // An id-bearing copy beats a words-only one; among two ids, the answerable one wins.
        val take = best == null || (copy.sessionId != null && best.sessionId == null) ||
            (copy.sessionId != null && best.sessionId != null && copy.answerable && !best.answerable)
        if (take) out[k] = copy
    }
    return out.values.toList()
}

/** The gateway snapshot's prompts whose server and prompt id no card already covers. */
internal fun gatewayPromptsNotInCards(prompts: List<GatewayPrompt>, cards: List<HermesPromptCard>): List<GatewayPrompt> {
    fun covered(p: GatewayPrompt) = p.promptId.isNotBlank() && cards.any {
        it.key.sessionId == p.sessionId && it.key.promptId == p.promptId
    }
    return prompts.filterNot(::covered)
}

/** The Hermes prompts a phone is waiting on, one entry per question: the pane's cards and the gateway snapshot's,
 * compared by server and prompt id (hd235). */
internal fun hermesWaits(serverId: String?, cards: List<HermesPromptCard>, prompts: List<GatewayPrompt>): List<PromptWait> =
    distinctWaits(
        (cards.map { PromptWait(it.serverId, it.key.sessionId, it.key.promptId,
            if (it.approval) "approval" else "clarify", answerable = it.native != null) } +
            prompts.map { PromptWait(serverId.orEmpty(), it.sessionId, it.promptId, it.kind, answerable = true) }),
    )

/** The gateway snapshot's prompts, minus any a Hermes card already covers, and minus the pane's own snapshot. */
internal fun additionalGatewayPrompts(vm: com.billmongan.herdrdroid.AppViewModel): List<GatewayPrompt> =
    com.billmongan.herdrdroid.questions.gatewayPromptsNotInCards(
        vm.hermesGatewayPrompts.filter { it.sessionId != vm.hermes?.externalPromptSnapshotSession?.id },
        vm.hermesPromptCards,
    )
