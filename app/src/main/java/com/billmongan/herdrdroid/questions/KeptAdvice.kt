package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.compose.runtime.mutableStateMapOf
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.store.KeyWorker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** A display cache. Only a live card can supply the lookup key. */
internal fun AdviceQuestion.keptKey(lead: String) = sha256Hex(JSONArray(listOf(
    serverId, KeptAnswer.occupantOf(pane), pane.id, lead, question, JSONArray(options)
)).toString().toByteArray())

internal class KeptAdvice(private val vm: AppViewModel) {
    private val store by lazy { vm.getApplication<Application>().getSharedPreferences("kept-advice", Context.MODE_PRIVATE) }
    private val data = mutableStateMapOf<String, String>()
    private val lock = Mutex()
    private var loaded = false

    suspend fun load() = lock.withLock {
        if (loaded || vm.locked) return@withLock
        val saved = KeyWorker.off {
            runCatching {
                val bytes = store.getString("rows", null) ?: return@runCatching JSONObject()
                JSONObject(String(DraftSeal.open(Base64.decode(bytes, Base64.NO_WRAP))))
            }.getOrNull()
        } ?: return@withLock
        if (vm.locked) return@withLock
        for (key in saved.keys()) {
            val row = saved.optJSONObject(key) ?: continue
            if (System.currentTimeMillis() - row.optLong("at") in 0..21_600_000L)
                data[key] = row.optString("value")
        }
        loaded = true
    }

    fun question(key: String): QuestionAdvice? = data[key]?.let {
        val row = JSONObject(it)
        val a = row.getJSONArray("answers")
        QuestionAdvice(List(a.length()) { i -> a.getString(i) }, row.getString("reason"))
    }

    fun request(row: AskRow): AskHint? = data[row.key]?.let {
        val o = JSONObject(it)
        AskHint(row.item.digest, o.getBoolean("approve"), o.getString("by"), o.getString("reason"), o.getBoolean("odd"), true, writtenMs = o.optLong("writtenMs"))
    }

    suspend fun questions(lead: String, open: List<AdviceQuestion>, found: Map<AdviceQuestion, QuestionAdvice>) =
        update(open.filterNot { it.shortened }.associate { q -> q.keptKey(lead) to found[q]?.let {
            JSONObject().put("answers", JSONArray(it.answers)).put("reason", it.reason).toString()
        } })

    suspend fun requests(open: List<AskRow>, hints: Map<String, AskHint>) =
        update(open.associate { row -> row.key to hints[row.key]?.takeIf { it.coordinator }?.let {
            JSONObject().put("approve", it.approve).put("by", it.by).put("reason", it.reason).put("odd", it.odd).put("writtenMs", it.writtenMs).toString()
        } })

    private suspend fun update(changes: Map<String, String?>) {
        if (changes.isEmpty() || vm.locked) return
        load()
        lock.withLock {
            if (!loaded || vm.locked || changes.all { data[it.key] == it.value }) return
            val snapshot = data.toMutableMap()
            for ((key, value) in changes) {
                snapshot.remove(key)
                if (value != null) snapshot[key] = value
            }
            val rows = snapshot.entries.toList().takeLast(128).associate { it.toPair() }
            val saved = KeyWorker.off {
                runCatching {
                    val out = JSONObject()
                    for ((key, value) in rows) out.put(key, JSONObject().put("at", System.currentTimeMillis()).put("value", value))
                    val bytes = DraftSeal.seal(out.toString().toByteArray())
                    store.edit().putString("rows", Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
                }.isSuccess
            }
            if (saved) {
                data.keys.retainAll(rows.keys)
                data.putAll(rows)
            }
        }
    }
}
