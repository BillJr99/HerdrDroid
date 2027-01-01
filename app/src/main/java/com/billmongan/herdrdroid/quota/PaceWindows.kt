package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.SeenReset
import com.billmongan.herdrdroid.herdr.isEstimableWindow
import com.billmongan.herdrdroid.herdr.paceWindowFor
import com.billmongan.herdrdroid.herdr.resetMillis
import com.billmongan.herdrdroid.store.AppPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/** How many resets to keep for one window: enough to see the length and a refill, small enough to stay cheap. */
private const val SEEN_RESET_LIMIT = 12

/** A refill can be read across more than two days of missed readings, but not across the eight kept. */
private const val REFILL_GAP_MS = 8 * 86_400_000L

private fun windowKey(serverId: String, agent: String, group: String?, label: String) =
    "$serverId|$agent|${group.orEmpty()}|$label"

/**
 * 2.3.24: keeps every reset the app has seen for each server, agent and usage window, then puts the pace window
 * each real item's provider, label or agent default implies back on the item. Saved with the reading, so it
 * survives a restart. An estimated percent is left alone: pace never infers from an estimate.
 */
internal fun resolvePaceWindows(
    prefs: AppPrefs,
    serverId: String,
    agent: String,
    r: QuotaReading,
    previous: QuotaReading?,
    zone: ZoneId,
    nowMs: Long = System.currentTimeMillis(),
): QuotaReading {
    if (QuotaProfiles.noPlan(agent)) return r
    val root = runCatching { JSONObject(prefs.quotaResets) }.getOrNull() ?: JSONObject()
    val prefix = "$serverId|$agent|"
    val seen = HashMap<String, MutableList<SeenReset>>()
    for (key in root.keys()) {
        if (!key.startsWith(prefix)) continue
        val arr = root.optJSONArray(key) ?: continue
        val list = seen.getOrPut(key) { mutableListOf() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list += SeenReset(o.optLong("at"), o.optLong("reset"), o.optString("text").ifBlank { null }, o.optBoolean("inferred"))
        }
    }
    val items = r.items.map { item ->
        val key = windowKey(serverId, agent, item.group, item.label)
        // Two Antigravity panes on different accounts both report group = null: their resets cannot be told apart,
        // so no cadence is kept for them.
        val ambiguousPool = QuotaProfiles.forAgent(agent)?.groupedModels == true && item.group == null
        if (!ambiguousPool && item.isEstimableWindow() && !item.estimated && !item.manual) {
            val named = item.resets?.let { resetMillis(it, r.at) }?.takeIf { it > 0 }
            val list = seen.getOrPut(key) { mutableListOf() }
            if (named != null) {
                // The provider's own reset moment, kept with its text so a time-zone change cannot split it.
                val text = item.resets?.trim()?.takeIf { it.isNotEmpty() }
                if (list.none { it.text?.trim() == text && it.reset == named }) list += SeenReset(r.at, named, text)
            } else {
                // An agent that reports only a percent (Vibe) still shows its refills: keep the fall to empty.
                val prior = previous?.takeIf { it.at < r.at && r.at - it.at <= REFILL_GAP_MS && !it.estimated }
                    ?.items?.firstOrNull {
                        it.label == item.label && it.group == item.group && !it.estimated && !it.manual
                    }
                if (prior != null && prior.usedPercent > 0 && item.usedPercent == 0.0) {
                    if (list.none { it.inferred && it.at == r.at }) list += SeenReset(r.at, r.at, inferred = true)
                }
            }
        }
        val list = if (ambiguousPool) emptyList<SeenReset>() else seen[key].orEmpty()
            .distinctBy { Triple(it.at, it.reset, it.text) }.sortedBy { it.at }
        val win = paceWindowFor(item, agent, zone, nowMs, r.at, list, previous)
        if (win == item.pace) item else item.copy(pace = win)
    }
    for ((key, list) in seen) {
        if (!key.startsWith(prefix)) continue
        val kept = list.distinctBy { Triple(it.at, it.reset, it.text) }.sortedBy { it.at }.takeLast(SEEN_RESET_LIMIT)
        root.put(key, JSONArray(kept.map {
            JSONObject().put("at", it.at).put("reset", it.reset).put("text", it.text ?: "").put("inferred", it.inferred)
        }))
    }
    prefs.quotaResets = root.toString()
    return r.copy(items = items)
}

/** The persisted resets for one window, for tests and diagnostics; empty when none were kept. */
internal fun seenResets(prefs: AppPrefs, serverId: String, agent: String, group: String?, label: String): List<SeenReset> {
    val arr = runCatching { JSONObject(prefs.quotaResets) }.getOrNull()?.optJSONArray(windowKey(serverId, agent, group, label))
        ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { SeenReset(it.optLong("at"), it.optLong("reset")) }
    }
}
