package com.billmongan.herdrdroid.herdr

import java.time.Instant

/**
 * dispatch-recovery-1229: an explicit ordered pool of model candidates for choosing one new
 * temporary worker.
 *
 * This is a selection rule, not a permission. Every candidate comes from a list the caller wrote
 * down in order, and a candidate is offered only when the server probe already reports its agent as
 * approved for this picker ([TmpProbe.approvedAgents]) and that agent is not excluded again here
 * ([TMP_EXCLUDED_AGENTS]). A name the probe never offered, or could not report, is never made
 * eligible: nothing widens what may be opened. Exactly one candidate is returned, so a pick opens
 * one pane and no candidate can be tried twice.
 *
 * Holds are group-aware, matching [shareAgentHolds]: the group key is [QuotaProfiles.key], so a
 * held group skips every candidate in it, while a probe pane and Antigravity's independent model
 * groups (`agy`, `gemini`) carry no shared figure and are left out. Candidates on a free route have
 * no quota profile at all, so no hold list can ever skip them.
 */
data class TmpModelCandidate(
    val agent: String,
    /** A launch `--model`, or null to use the launcher's own default for this agent. */
    val model: String? = null,
)

/** One pick: the chosen candidate and every pool entry skipped before it, in pool order. */
data class TmpPoolPick(val candidate: TmpModelCandidate, val skipped: List<TmpModelCandidate> = emptyList())

/** The shape the launcher validates (tmp_pane.py MODEL_RE), so an unpickable model never reaches an open. */
private val TMP_MODEL = Regex("""^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,99}$""")

/**
 * Returns the first eligible candidate in [pool] order, or null when none is eligible. Repeated
 * `(agent, model)` entries collapse to their first occurrence, so a duplicated line cannot open
 * twice. [TmpPoolPick.skipped] lists the candidates passed over, in order, which keeps the choice
 * explainable.
 */
internal fun pickTmpModelCandidate(
    pool: List<TmpModelCandidate>,
    approved: List<TmpAgent>,
    heldGroups: Set<String>,
): TmpPoolPick? {
    if (pool.isEmpty()) return null
    val reported = approved.associateBy { it.name }
    val seen = HashSet<Pair<String, String?>>()
    val skipped = ArrayList<TmpModelCandidate>()
    for (entry in pool) {
        val agent = entry.agent.trim()
        val model = entry.model?.trim()?.ifBlank { null }
        if (agent.isEmpty() || !seen.add(agent to model)) continue
        val probe = reported[agent]
        // Not offered by this probe, or the probe could not report it: never eligible.
        if (probe == null || probe.unknown) { skipped.add(entry); continue }
        // Approved here as well, so no other server's reply can widen the picker.
        if (agent in TMP_EXCLUDED_AGENTS) { skipped.add(entry); continue }
        // A launch model only when the launcher takes one and the value would pass its check.
        if (model != null && (probe.modelFlag != true || !TMP_MODEL.matches(model))) { skipped.add(entry); continue }
        val group = QuotaProfiles.key(agent)
        if (group != null && group in heldGroups) { skipped.add(entry); continue }
        return TmpPoolPick(TmpModelCandidate(agent, model), skipped)
    }
    return null
}

/**
 * The shared quota groups a hold covers right now, with [shareAgentHolds]'s key rule: probes and
 * Antigravity's independent model groups carry no shared figure, so they never hold a group.
 */
internal fun heldQuotaGroups(panes: List<Pane>, now: Instant): Set<String> =
    panes.filter { it.quotaHold?.active(now) == true }.mapNotNull { p ->
        QuotaProfiles.key(p.agent)?.takeUnless { p.isProbe || it == "agy" || it == "gemini" }
    }.toSet()
