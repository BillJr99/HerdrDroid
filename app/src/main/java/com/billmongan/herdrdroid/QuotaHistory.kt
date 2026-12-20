package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UsageChange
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

/** Every agent with readings on the open server: its latest reading and its history. */
internal fun buildUsageOverview(
    serverId: String?,
    quotas: Map<String, QuotaReading>,
    quotaHistory: String,
): List<Triple<String, QuotaReading, List<AppViewModel.QuotaPoint>>> {
    val sid = serverId ?: return emptyList()
    return quotas.entries.sortedBy { it.key }.map { (k, r) ->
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
