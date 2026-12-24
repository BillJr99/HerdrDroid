package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
import com.billmongan.herdrdroid.ui.quotaPercent
import org.json.JSONObject

/**
 * 2.3.2: one window of an agent's quota as it reads now, for a per task limit. [at]: when the figure was read.
 * [old]: why it can't stop anything, or null.
 */
internal data class BudgetReading(val window: String, val percent: Double, val at: Long, val resets: String? = null,
    val estimated: Boolean = false, val old: String? = null)

/** STOPPED: Stop was sent. UNSURE: it may have been (the link dropped, or the app ended while sending). */
internal enum class BudgetState { ARMED, STOPPED, UNSURE }

/**
 * "Stop and ask after [more] % of [window]", counted from [base]. [last] is the newest figure that counted, read at
 * [lastAt]. It belongs to the agent that was in the pane when it was set.
 */
internal data class TaskBudget(val agent: String, val terminalId: String?, val sessionId: String?, val window: String, val more: Int,
    val base: Double, val last: Double, val lastAt: Long, val resets: String? = null, val estimated: Boolean = false,
    val state: BudgetState = BudgetState.ARMED) {
    val stopsAt: Double get() = base + more

    /** The agent the limit was set for. A terminal id, where there is one, outlives the session id, which moves on /clear. */
    fun holds(pane: Pane): Boolean = ruleAgent(pane.agent) == agent &&
        if (terminalId != null) pane.terminalId == terminalId else pane.sessionId == sessionId

    /** [r] can count: it is of this window, current, and no older than the last one that did. */
    private fun counts(r: BudgetReading?): Boolean = r != null && r.window == window && r.old == null && r.at >= lastAt

    /** This limit after [r]. A window that reset starts the count again from the new figure. */
    fun read(r: BudgetReading?): TaskBudget {
        if (state != BudgetState.ARMED || r == null || !counts(r)) return this
        val reset = resets != null && r.resets != null && !sameResetTime(resets, lastAt, r.resets, r.at) ||
            // An estimate and a real figure may differ either way; only two of a kind show a fall.
            r.estimated == estimated && r.percent < last - 1
        return copy(base = if (reset) r.percent else base, last = r.percent, lastAt = r.at, resets = r.resets, estimated = r.estimated)
    }

    fun due(r: BudgetReading?): Boolean =
        state == BudgetState.ARMED && counts(r) && read(r).let { it.last >= it.stopsAt - 1e-9 }

    fun toJson(): JSONObject = JSONObject().put("agent", agent).put("terminal", terminalId).put("session", sessionId)
        .put("window", window).put("more", more).put("base", base).put("last", last).put("lastAt", lastAt)
        .put("resets", resets).put("estimated", estimated).put("state", state.name)

    companion object {
        /** A new limit for [pane] from what is read now; null when it can't be set. */
        fun set(pane: Pane, r: BudgetReading?, more: Int): TaskBudget? {
            if (r == null || r.old != null || !hasStableOccupant(pane) || more < 1 || r.percent + more > 100) return null
            return TaskBudget(ruleAgent(pane.agent) ?: return null, pane.terminalId?.ifBlank { null }, pane.sessionId, r.window, more,
                r.percent, r.percent, r.at, r.resets, r.estimated)
        }

        /** The saved limits, by "server|pane". A row that can't be read is left out. */
        fun parse(json: String): Map<String, TaskBudget> {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
            return buildMap {
                root.keys().forEach { key ->
                    runCatching {
                        val o = root.getJSONObject(key)
                        fun text(name: String) = if (o.isNull(name)) null else o.getString(name)
                        put(key, TaskBudget(o.getString("agent"), text("terminal"), text("session"), o.getString("window"), o.getInt("more"),
                            o.getDouble("base"), o.getDouble("last"), o.getLong("lastAt"), text("resets"), o.getBoolean("estimated"),
                            BudgetState.valueOf(o.getString("state"))))
                    }
                }
            }
        }

        fun toJson(all: Map<String, TaskBudget>): String = JSONObject().apply { all.forEach { (k, v) -> put(k, v.toJson()) } }.toString()
    }
}

/**
 * The windows a limit can be set on, from what the app shows for this agent: the account's 5 hour and weekly windows
 * in [usage] (those of [model]'s group, where a provider has groups), a limit the user set there, or, for an agent
 * with no account reading, the pane's own figure [shown].
 */
internal fun budgetReadings(usage: QuotaReading?, shown: PaneQuotaReading?, model: String?, nowMs: Long): List<BudgetReading> {
    fun old(past: Boolean, offline: Boolean, from: String?, at: Long, resets: String?): String? = when {
        offline -> "the server it was read on can't be reached"
        past || nowMs - at > QUOTA_REPORT_MAX_AGE_MS -> "the last reading is old"
        from != null -> "the figure was read on another server"
        resets != null && resetMillis(resets, at)?.let { it <= nowMs } == true -> "the window reset and has no new reading"
        else -> null
    }
    if (usage == null) {
        val r = shown ?: return emptyList()
        val at = r.observedAt.toEpochMilli()
        return listOf(BudgetReading("quota", r.usedPercent, at, null, r.estimated, old(r.past, r.offline, r.from, at, null)))
    }
    val group = if (usage.groupPercents.isEmpty()) null else quotaGroupOfModel(model) ?: return emptyList()
    return usage.items.filter { it.isEstimableWindow() && (group == null || it.group == null || it.group == group) }
        .mapNotNull { i ->
            val window = if (i.manual) i.label else quotaWindowName(i.label)?.takeIf { it.endsWith("5h") || it.endsWith("week") }
            // An estimate between two readings counts by the last real figure. A limit the user set has only its own.
            val estimated = i.manual || i.estimated && i.realPercent == null
            window?.let {
                BudgetReading(it, if (i.manual) i.usedPercent else i.realUsedPercent(), usage.at, i.resets, estimated,
                    old(usage.past, usage.offline, usage.from, usage.at, i.resets))
            }
        }
        .groupBy { it.window }.map { (_, same) -> same.maxBy { it.percent } }
}

internal fun budgetWindowLabel(window: String): String = when {
    window.endsWith("5h") -> window.removeSuffix("5h") + "5 hour window"
    window.endsWith("week") -> window.removeSuffix("week") + "weekly window"
    else -> window
}

/** "41%", or "an estimated 41%". */
internal fun budgetPercent(percent: Double, estimated: Boolean): String = (if (estimated) "an estimated " else "") + quotaPercent(percent)
