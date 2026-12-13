package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import org.json.JSONArray
import org.json.JSONObject

/** Models seen in [agent]'s panes, now and before (newest first), for the model menu. */
internal fun knownModelsForAgent(agent: String?, seenModelsJson: String, panes: List<Pane>, models: Map<String, String>): List<String> {
    val a = agent?.lowercase() ?: return emptyList()
    val stored = runCatching { JSONObject(seenModelsJson).optJSONArray(a) }.getOrNull()
    val before = (0 until (stored?.length() ?: 0)).map { stored!!.getString(it) }
    val now = panes.filter { it.agent?.lowercase() == a }.mapNotNull { models[it.id] }
    return (now + before).filter { it.isNotBlank() && !it.contains(' ') }.distinct().take(8)
}

/** Merges the current pane models into the persisted seen-models JSON, returning the updated JSON or null on error. */
internal fun mergeSeenModelsJson(seenModelsJson: String, panes: List<Pane>, models: Map<String, String>): String? = runCatching {
    val all = JSONObject(seenModelsJson)
    for (p in panes) {
        val m = models[p.id]?.takeIf { it.isNotBlank() && !it.contains(' ') } ?: continue
        val a = p.agent?.lowercase() ?: continue
        val arr = all.optJSONArray(a) ?: JSONArray()
        val list = listOf(m) + (0 until arr.length()).map { arr.getString(it) }.filter { it != m }
        all.put(a, JSONArray(list.take(8)))
    }
    all.toString()
}.getOrNull()

/** Formats a card's model line with its effort when effort is not already part of the model name. */
internal fun formatModelLine(model: String?, effort: String?): String? = when {
    model == null -> effort?.let { "$it effort" }
    effort == null || model.contains(effort, ignoreCase = true) -> model
    else -> "$model · $effort"
}
