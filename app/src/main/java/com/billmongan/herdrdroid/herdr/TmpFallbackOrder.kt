package com.billmongan.herdrdroid.herdr

import java.time.Instant

/**
 * dispatch-recovery-1229: the ordered backup list behind the New temporary pane sheet's opt-in
 * fallback, and the hold check that also covers a free route.
 *
 * The sheet writes no pool of its own. The candidates are the server probe's approved agents in
 * probe order, minus the agent already chosen, so the order the operator sees in the picker is the
 * order a fallback is taken in. The pick itself stays [pickTmpModelCandidate] from TmpModelPool.kt:
 * that rule alone decides approval, exclusion, model shape and quota-group holds.
 *
 * [heldQuotaGroups] keys a hold by quota group, and a free-route agent (pi, opencode, freehand) has
 * no quota profile at all, so an explicit hold on a free-route tab is not shared and would not stop a
 * fallback. [tmpHeldTargets] adds the normalized agent name of every held non-probe pane, so a hold
 * on `pi-tmp1` also blocks candidate `pi`.
 */

/** A temporary tab's numbered tail: "claude-tmp2", "pi-tmp1", "codex-3" (mirrors Quota's NUMBER_SUFFIX). */
private val TMP_AGENT_NUMBER = Regex("[-_]?(tmp)?\\d+$")

/** The agent a temporary tab really runs, lowercased, without its numbered tail. */
internal fun tmpAgentBase(agent: String?): String =
    agent?.trim()?.lowercase()?.let { TMP_AGENT_NUMBER.replace(it, "") }.orEmpty()

/**
 * Every target a hold covers right now: the shared quota groups from [heldQuotaGroups], plus the
 * normalized agent name of each held non-probe pane, so an explicit free-route hold is not bypassed.
 */
internal fun tmpHeldTargets(panes: List<Pane>, now: Instant): Set<String> {
    val targets = heldQuotaGroups(panes, now).toHashSet()
    for (p in panes) {
        if (p.isProbe || p.quotaHold?.active(now) != true) continue
        val base = tmpAgentBase(p.agent)
        if (base.isNotEmpty()) targets.add(base)
    }
    return targets
}

/** True when [agent] is covered by [held]: by its normalized name, or by its quota group. */
internal fun isTmpAgentHeld(agent: String?, held: Set<String>): Boolean {
    val base = tmpAgentBase(agent)
    if (base.isNotEmpty() && base in held) return true
    val group = QuotaProfiles.key(agent) ?: return false
    return group in held
}

/**
 * The ordered fallback candidates for a sheet: the probe's approved agents in probe order, minus
 * the chosen agent, with a launch model only where that launcher takes one. Unknown agents are
 * dropped here; [pickTmpModelCandidate] re-checks approval, exclusion, model shape and group holds.
 */
internal fun tmpFallbackPool(agents: List<TmpAgent>, chosenAgent: String?): List<TmpModelCandidate> {
    val chosen = tmpAgentBase(chosenAgent)
    return agents.filterNot { it.unknown || tmpAgentBase(it.name) == chosen }.map { a ->
        TmpModelCandidate(a.name, a.defaultModel?.trim()?.ifBlank { null }?.takeIf { a.modelFlag == true })
    }
}

/**
 * The first eligible fallback, or null. [pickTmpModelCandidate] is the selection rule; the pool is
 * first reduced by [heldTargets] so an explicit free-route hold, which has no quota group to share,
 * is honored too.
 */
internal fun pickTmpFallback(
    pool: List<TmpModelCandidate>,
    approved: List<TmpAgent>,
    heldGroups: Set<String>,
    heldTargets: Set<String>,
): TmpPoolPick? = pickTmpModelCandidate(pool.filterNot { isTmpAgentHeld(it.agent, heldTargets) }, approved, heldGroups)
