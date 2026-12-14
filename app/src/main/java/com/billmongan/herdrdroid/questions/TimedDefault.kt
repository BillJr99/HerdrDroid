package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.approvesFromNowOn
import com.billmongan.herdrdroid.herdr.blockedChoiceReason

/** The word that marks a recommended option as reversible (lowercase, whole word). */
private val REVERSIBLE_WORD = Regex("""\breversible\b""", RegexOption.IGNORE_CASE)

/** True for an approval or permission card, which never auto-picks. */
private fun isApprovalCard(prompt: Prompt): Boolean =
    prompt.approvalIdentity != null || prompt.openCodePermission

/** The recommended choice if it is safe to auto-pick (never an always-allow or blocked option). */
private fun eligibleRecommended(prompt: Prompt): Choice? =
    recommendedChoice(prompt)?.takeUnless {
        approvesFromNowOn(it) || blockedChoiceReason(it) != null
    }

/** True when the question or a choice label carries the word "reversible" (never guessed). */
private fun reversibleMarked(prompt: Prompt): Boolean =
    REVERSIBLE_WORD.containsMatchIn(prompt.question) ||
        prompt.choices.any { REVERSIBLE_WORD.containsMatchIn(it.label) } ||
        (prompt.parts?.blocks?.any { REVERSIBLE_WORD.containsMatchIn(it.text) } == true)

/**
 * 2.2.17 timed defaults, off by default: the entries whose recommended option the app picks on
 * its own once it has waited at least [minutes] minutes. Eligible only when [enabled], the entry
 * is READY, its recommended choice exists and is neither always-allow nor blocked, [riskOf] is
 * LOW, the question or label carries the word "reversible", it waited at least [minutes] minutes,
 * it is not [vetoed] (a key the user chose to keep waiting), and it is not an approval or
 * permission card. Never for policy asks, deletes, pushes or money (all HIGH). Oldest waiting first.
 */
internal fun dueDefaults(
    entries: List<QuestionEntry>,
    now: Long,
    minutes: Long,
    enabled: Boolean,
    vetoed: Set<String>,
): List<QuestionEntry> {
    if (!enabled || minutes < 1) return emptyList()
    val waitMs = minutes * 60_000L
    return entries.filter { e ->
        val p = e.prompt ?: return@filter false
        e.state == EntryState.READY &&
            e.key !in vetoed &&
            now - e.since >= waitMs &&
            !isApprovalCard(p) &&
            riskOf(p) == Risk.LOW &&
            reversibleMarked(p) &&
            eligibleRecommended(p) != null
    }.sortedBy { it.since }
}

/** Milliseconds until [entry] is due (null when it can never be picked by the timed default). */
internal fun timedDefaultRemainingMs(entry: QuestionEntry, now: Long, minutes: Long, enabled: Boolean, vetoed: Set<String>): Long? {
    if (!enabled || minutes < 1 || entry.key in vetoed) return null
    val p = entry.prompt ?: return null
    if (entry.state != EntryState.READY || isApprovalCard(p) || riskOf(p) != Risk.LOW ||
        !reversibleMarked(p) || eligibleRecommended(p) == null) return null
    val remaining = minutes * 60_000L - (now - entry.since)
    return remaining.coerceAtLeast(0L)
}
