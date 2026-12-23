package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UsageChange
import com.billmongan.herdrdroid.herdr.resetTime
import com.billmongan.herdrdroid.herdr.shortReset
import com.billmongan.herdrdroid.herdr.usageChange
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import org.json.JSONArray
import org.json.JSONObject

/** Keeps each agent's readings for eight days (at most 400) for the usage charts. */
internal fun recordQuotaHistory(
    app: Application,
    prefs: AppPrefs,
    servers: List<Server>,
    alertUsage: Boolean,
    serverId: String,
    agentKey: String,
    r: QuotaReading,
) {
    runCatching {
        val all = JSONObject(prefs.quotaHistory)
        val k = "$serverId|$agentKey"
        val arr = all.optJSONArray(k) ?: JSONArray()
        // The same saved report read again is the same reading, not a new point.
        if (arr.length() > 0 && arr.getJSONObject(arr.length() - 1).optLong("at") == r.at) return
        val prev = if (arr.length() > 0) arr.getJSONObject(arr.length() - 1).optJSONObject("used") else null
        if (prev != null) postUsageAlerts(app, servers, alertUsage, serverId, agentKey, prev, r)
        arr.put(JSONObject().put("at", r.at).put("used", JSONObject(r.items.associate { it.label to it.usedPercent })))
        val cutoff = r.at - 8L * 24 * 3600 * 1000
        val kept = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { it.optLong("at") >= cutoff }.takeLast(400)
        all.put(k, JSONArray(kept))
        prefs.quotaHistory = all.toString()
    }
}

/**
 * Compares a new reading with the one before for the same agent: a limit that went past 80% or
 * 95% since, or that dropped back (a reset), gets one notification.
 */
private fun postUsageAlerts(
    app: Application,
    servers: List<Server>,
    alertUsage: Boolean,
    serverId: String,
    agentKey: String,
    prev: JSONObject,
    r: QuotaReading,
) {
    if (!alertUsage) return
    val server = servers.firstOrNull { it.id == serverId }?.label ?: ""
    val name = Pane("", "", "", agentKey, Status.UNKNOWN, "", "").agentName
    for (i in r.items) {
        if (!prev.has(i.label)) continue
        val was = prev.optDouble(i.label)
        val now = i.usedPercent
        when (usageChange(was, now)) {
            is UsageChange.Crossed -> Notify.usage(
                app,
                serverId,
                agentKey,
                i.label,
                "$name is at ${now.toInt()}% · $server",
                "${i.label}: ${now.toInt()}% used" + (i.resets?.let { ", resets ${shortReset(it)}" } ?: ""),
            )
            UsageChange.Reset -> Notify.usage(
                app,
                serverId,
                agentKey,
                i.label,
                "$name's limit reset · $server",
                "${i.label}: back to ${now.toInt()}% used (was ${was.toInt()}%)",
            )
            null -> {}
        }
    }
}

/** One agent's usage across every saved server: one group per account, with a merged chart history (2.3.0). */
internal data class UsageAccount(val agent: String, val readings: List<SourcedQuota>, val history: List<AppViewModel.QuotaPoint>)

/**
 * 2.3.0: merges every server's saved readings into one entry per agent and one per account. Two readings of the
 * same window stay one entry, taking the newest; a different plan name, or the same window with reset times more than
 * ten minutes apart that are both still ahead, is a different account and gets its own named entry. History points from
 * every server are merged and identical points are kept once.
 */
internal fun buildUsageAccounts(
    servers: List<Pair<String, Map<String, SourcedQuota>>>,
    quotaHistory: String,
    nowMs: Long,
): List<UsageAccount> {
    val byAgent = servers.flatMap { (sid, quotas) -> quotas.map { (agent, source) -> Triple(agent, sid, source) } }
        .groupBy({ it.first }, { Triple(it.second, it.third.reading, it.third) })
    return byAgent.entries.sortedBy { it.key }.map { (agent, found) ->
        val accounts = mutableListOf<MutableList<Triple<String, QuotaReading, SourcedQuota>>>()
        for (item in found.sortedBy { it.second.at }) {
            val same = accounts.firstOrNull { g -> g.any { sameAccount(it.second, item.second, nowMs) } }
            if (same == null) accounts += mutableListOf(item) else same += item
        }
        UsageAccount(agent, accounts.map { g -> g.maxByOrNull { it.second.at }!!.third }, mergeHistory(agent, servers, quotaHistory))
    }
}

/** Same account when the plan name matches and the window reset does not clearly disagree (2.3.0). */
private fun sameAccount(a: QuotaReading, b: QuotaReading, nowMs: Long): Boolean {
    val left = a.plan ?: return true
    val right = b.plan ?: return true
    if (left.label != right.label) return false
    val ra = left.resets?.let { resetMillis(it, a.at) } ?: return true
    val rb = right.resets?.let { resetMillis(it, b.at) } ?: return true
    return Math.abs(ra - rb) <= 10 * 60_000L || ra <= nowMs || rb <= nowMs
}

private fun resetMillis(reset: String, at: Long): Long? = runCatching { java.time.Instant.parse(reset).toEpochMilli() }
    .getOrNull() ?: resetTime(reset, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))?.toInstant()?.toEpochMilli()

private fun mergeHistory(agent: String, servers: List<Pair<String, Map<String, SourcedQuota>>>, quotaHistory: String): List<AppViewModel.QuotaPoint> {
    val root = runCatching { JSONObject(quotaHistory) }.getOrNull() ?: return emptyList()
    val out = mutableListOf<AppViewModel.QuotaPoint>()
    for ((sid, _) in servers) {
        val arr = root.optJSONArray("$sid|$agent") ?: continue
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val u = o.getJSONObject("used")
            out += AppViewModel.QuotaPoint(o.optLong("at"), u.keys().asSequence().associateWith { u.optDouble(it) })
        }
    }
    return out.distinctBy { it.at to it.used.entries.sortedWith(compareBy({ it.key }, { it.value })) }.sortedBy { it.at }
}

/** Every agent with readings on the open server: its latest reading and its history. */
internal fun buildUsageOverview(
    quotas: Map<String, SourcedQuota>,
    quotaHistory: String,
): List<Triple<String, QuotaReading, List<AppViewModel.QuotaPoint>>> {
    return quotas.entries.sortedBy { it.key }.map { (k, source) ->
        val (sid, r) = source
        val hist = runCatching {
            val arr = JSONObject(quotaHistory).optJSONArray("$sid|$k") ?: JSONArray()
            (0 until arr.length()).map { n ->
                val o = arr.getJSONObject(n)
                val u = o.getJSONObject("used")
                AppViewModel.QuotaPoint(o.optLong("at"), u.keys().asSequence().associateWith { u.optDouble(it) })
            }
        }.getOrDefault(emptyList())
        Triple(k, r, hist)
    }
}
