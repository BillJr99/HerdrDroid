package com.billmongan.herdrdroid.store

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * S5a restart record for an app-opened temporary pane (pane-features-PLAN 3.4, decision 5).
 * Stores the pinned identity, origin pane link, wall-clock send time, one-shot offer state, and
 * permanent Keep dismissal across app restarts.
 */
internal data class TmpOpenedRecord(
    val serverId: String,
    val tabId: String,
    val label: String,
    val paneId: String? = null,
    val originPaneId: String? = null,
    val sentAtWallMs: Long,
    val offered: Boolean = false,
    val dismissed: Boolean = false,
)

/**
 * Versioned strict JSON codec for [TmpOpenedRecord] lists.
 * Malformed payloads return empty, and individual corrupt items are skipped without type coercion.
 */
internal object TmpOpenedCodec {
    const val SCHEMA_VERSION = 1
    const val MAX_RECORDS = 64

    fun encode(records: List<TmpOpenedRecord>): String {
        val dedup = LinkedHashMap<Pair<String, String>, TmpOpenedRecord>()
        for (rec in records) {
            if (rec.serverId.isBlank() || rec.tabId.isBlank() || rec.label.isBlank() || rec.sentAtWallMs < 0L) continue
            val key = rec.serverId to rec.tabId
            dedup.remove(key)
            dedup[key] = rec
        }
        val bounded = dedup.values.toList().let { if (it.size > MAX_RECORDS) it.takeLast(MAX_RECORDS) else it }
        val items = JSONArray()
        for (rec in bounded) {
            items.put(
                JSONObject()
                    .put("serverId", rec.serverId)
                    .put("tabId", rec.tabId)
                    .put("label", rec.label)
                    .put("paneId", rec.paneId?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                    .put("originPaneId", rec.originPaneId?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                    .put("sentAt", rec.sentAtWallMs)
                    .put("offered", rec.offered)
                    .put("dismissed", rec.dismissed),
            )
        }
        return JSONObject()
            .put("v", SCHEMA_VERSION)
            .put("items", items)
            .toString()
    }

    fun decode(raw: String?): List<TmpOpenedRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = try {
            JSONObject(raw)
        } catch (_: JSONException) {
            return emptyList()
        }
        if ((root.opt("v") as? Number)?.takeIf { it is Int || it is Long }?.toInt() != SCHEMA_VERSION) {
            return emptyList()
        }
        val items = root.opt("items") as? JSONArray ?: return emptyList()
        val dedup = LinkedHashMap<Pair<String, String>, TmpOpenedRecord>()
        for (i in 0 until items.length()) {
            val item = items.opt(i) as? JSONObject ?: continue
            val rec = decodeItem(item) ?: continue
            val key = rec.serverId to rec.tabId
            dedup.remove(key)
            dedup[key] = rec
        }
        val list = dedup.values.toList()
        return if (list.size > MAX_RECORDS) list.takeLast(MAX_RECORDS) else list
    }

    private fun decodeItem(o: JSONObject): TmpOpenedRecord? {
        val serverId = reqString(o, "serverId") ?: return null
        val tabId = reqString(o, "tabId") ?: return null
        val label = reqString(o, "label") ?: return null
        val (paneOk, paneId) = optString(o, "paneId")
        if (!paneOk) return null
        val (originOk, originPaneId) = optString(o, "originPaneId")
        if (!originOk) return null
        val sentAt = reqLong(o, "sentAt") ?: return null
        val (offeredOk, offered) = optBool(o, "offered")
        if (!offeredOk) return null
        val (dismissedOk, dismissed) = optBool(o, "dismissed")
        if (!dismissedOk) return null
        return TmpOpenedRecord(
            serverId = serverId,
            tabId = tabId,
            label = label,
            paneId = paneId,
            originPaneId = originPaneId,
            sentAtWallMs = sentAt,
            offered = offered,
            dismissed = dismissed,
        )
    }

    private fun reqString(o: JSONObject, key: String): String? =
        (o.opt(key) as? String)?.takeIf { it.isNotBlank() }

    private fun optString(o: JSONObject, key: String): Pair<Boolean, String?> {
        val v = o.opt(key)
        if (v == null || v === JSONObject.NULL) return true to null
        return if (v is String && v.isNotBlank()) true to v else false to null
    }

    private fun reqLong(o: JSONObject, key: String): Long? {
        val v = o.opt(key)
        val n = when (v) {
            is Long -> v
            is Int -> v.toLong()
            else -> return null
        }
        return n.takeIf { it >= 0L }
    }

    private fun optBool(o: JSONObject, key: String): Pair<Boolean, Boolean> {
        val v = o.opt(key)
        if (v == null || v === JSONObject.NULL) return true to false
        return if (v is Boolean) true to v else false to false
    }
}

/** SharedPreferences-backed persistence for [TmpOpenedRecord] entries, seamable in pure JVM tests. */
internal class TmpOpenedStore internal constructor(
    private val readRaw: () -> String?,
    private val writeRaw: (String) -> Unit,
) {
    private val lock = Any()

    constructor(context: Context) : this(
        context.getSharedPreferences("app", Context.MODE_PRIVATE).let { prefs ->
            { prefs.getString(PREF_KEY, null) }
        },
        context.getSharedPreferences("app", Context.MODE_PRIVATE).let { prefs ->
            { encoded -> prefs.edit().putString(PREF_KEY, encoded).apply() }
        },
    )

    fun load(): List<TmpOpenedRecord> = synchronized(lock) { TmpOpenedCodec.decode(readRaw()) }

    fun save(records: List<TmpOpenedRecord>) = synchronized(lock) { writeRaw(TmpOpenedCodec.encode(records)) }

    private companion object {
        const val PREF_KEY = "tmpOpened"
    }
}
