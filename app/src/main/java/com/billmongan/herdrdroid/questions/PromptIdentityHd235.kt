package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.GatewayPrompt as SnapshotPrompt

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
    val state: EntryState = EntryState.READY,
    val attached: Boolean = false,
    val index: Int = -1,
    val paneId: String? = null,
)

private fun PromptWait.identity() = if (kind == "approval") words else fold(words)
private fun fold(words: String): String = words.trim().lowercase().replace(Regex("\\s+"), " ")

/** Prefer an attached chat over a gateway prompt, then a gateway prompt over a summary. */
internal fun distinctWaits(copies: List<PromptWait>): List<PromptWait> {
    val live = copies.filterNot { it.state == EntryState.ANSWERED }
    val (named, unnamed) = live.partition { !it.sessionId.isNullOrBlank() && !it.promptId.isNullOrBlank() }
    val best = named.groupBy { Triple(it.serverId, it.sessionId, it.promptId) }.values.map { group ->
        group.maxBy { if (!it.answerable) 0 else if (it.attached) 2 else 1 }
    }
    val summaries = unnamed.distinctBy { Triple(it.serverId to it.sessionId, it.kind to it.paneId, it.identity()) }
    return best + summaries.filterNot { summary ->
        named.any {
            it.serverId == summary.serverId && (summary.kind.isEmpty() || it.kind == summary.kind) &&
                if (summary.sessionId.isNullOrBlank()) it.identity() == summary.identity()
                else it.sessionId == summary.sessionId
        }
    }
}

/** Gateway snapshots belong to the open server. Only compare pane text for Hermes prompts without a gateway id. */
internal fun distinctWaitingRows(all: List<Waiting>, gatewayServer: String?): List<Waiting> {
    val copiesByKey = hermesCopies(all.filterIsInstance<Waiting.Question>().map { it.entry })
    val rows = all.filterNot { it is Waiting.Question && it.entry.key in copiesByKey }
    val server = gatewayServer ?: rows.filterIsInstance<Waiting.Hermes>().firstOrNull()?.card?.serverId.orEmpty()
    val copies = rows.mapIndexedNotNull { index, row ->
        when (row) {
            is Waiting.Hermes -> with(row.card) {
                if (key.sessionId.isBlank() || (key.promptId.isBlank() && native != null)) null else
                    PromptWait(serverId, key.sessionId, key.promptId, if (approval) "approval" else "clarify",
                        native?.command ?: native?.title ?: summary, native != null, attached = native != null, index = index)
            }
            is Waiting.Gateway -> with(row.prompt) {
                if (sessionId.isBlank() || promptId.isBlank()) null else
                    PromptWait(server, sessionId, promptId, kind, if (isApproval) command else question, true, index = index)
            }
            is Waiting.Question -> with(row.entry) {
                val p = prompt ?: return@mapIndexedNotNull null
                if (!p.hermesTelegram && source.pane.agent != "hermes") return@mapIndexedNotNull null
                val command = p.hermesApprovalText()
                val words = command ?: if (p.hermesTelegram) p.parts?.details?.firstOrNull() else p.question
                if (words.isNullOrBlank() || state == EntryState.ANSWERED) null else
                    PromptWait(source.serverId, kind = if (command == null) "clarify" else "approval",
                        words = words, state = state, index = index, paneId = source.pane.id.takeIf { command != null })
            }
            else -> null
        }
    }
    // An approval request that a dialog asks too went already: WaitingOnYou.listed also checks whose it is.
    if (copies.size < 2) return rows
    val dropped = copies.mapTo(HashSet()) { it.index }
    distinctWaits(copies).forEach { dropped.remove(it.index) }
    return rows.filterIndexed { index, _ -> index !in dropped }
}

/** The gateway snapshot's prompts whose server and prompt id no card already covers. */
internal fun gatewayPromptsNotInCards(prompts: List<SnapshotPrompt>, cards: List<HermesPromptCard>): List<SnapshotPrompt> {
    fun covered(p: SnapshotPrompt) = p.promptId.isNotBlank() && cards.any {
        it.key.sessionId == p.sessionId && it.key.promptId == p.promptId
    }
    return prompts.filterNot(::covered)
}
