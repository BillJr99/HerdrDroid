package com.billmongan.herdrdroid

import android.content.Context
import android.util.Base64
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.store.VaultLocked
import org.json.JSONArray

/** Sealed answers only. Never store a send operation or a Submit tap. Use KeyWorker.save and KeyWorker.fetch so changes run in order off the UI thread. */
internal class ClaudeDraftStore(context: Context) {
    private val prefs = context.getSharedPreferences("composer-drafts", Context.MODE_PRIVATE)

    private fun key(server: String, pane: String) =
        "claude-answer|" + sha256Hex(JSONArray(listOf(server, pane)).toString().toByteArray())

    fun put(server: String, pane: String, words: String): Boolean = try {
        val id = key(server, pane)
        // Bind the sealed words to this pane even if a saved value is copied to another entry.
        val sealed = DraftSeal.seal("$id\n$words".toByteArray())
        prefs.edit().putString(id, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    } catch (_: Exception) {
        false
    }

    fun get(server: String, pane: String): String? {
        val id = key(server, pane)
        return try {
            val sealed = prefs.getString(id, null) ?: return null
            val saved = String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP)), Charsets.UTF_8)
            saved.takeIf { it.startsWith("$id\n") }?.substringAfter('\n')
        } catch (e: VaultLocked) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun clear(server: String, pane: String): Boolean = prefs.edit().remove(key(server, pane)).commit()
}

/** Match the complete call across connections. A synthetic call id cannot identify a repeated ask. */
private fun draftIdentity(ask: StructuredQuestion, binding: List<Any?>): String? {
    val who = binding.getOrNull(1) as? Occupant ?: return null
    if (!who.stable || !ask.realCallId || ask.callId.isBlank() || !ask.open) return null
    val steps = ask.steps.map { step ->
        listOf(step.header, step.question, step.multi, step.options.map { listOf(it.label, it.note) })
    }
    return sha256Hex(JSONArray(listOf(who.pane, who.tab, who.workspace, who.agent, who.cwd,
        who.terminalId, who.sessionId, ask.callId, steps, ask.lead, ask.notes)).toString().toByteArray())
}

private const val PICKS = "picks-v1\n"

internal fun AnswerPlan.savedPicks(): String {
    val id = draftIdentity(ask, binding) ?: return words()
    val rows = answers.map { (index, labels) -> listOf(index, labels, index in typed) }
    return PICKS + JSONArray(listOf(id, words(), rows)).toString()
}

internal fun savedWords(saved: String): String = if (!saved.startsWith(PICKS)) saved else
    runCatching { JSONArray(saved.removePrefix(PICKS)).getString(1) }.getOrDefault("")

internal fun returnedPicks(saved: String, ask: StructuredQuestion, binding: List<Any?>, at: Int): AnswerPlan? {
    if (!saved.startsWith(PICKS) || at !in ask.steps.indices) return null
    return runCatching {
        val data = JSONArray(saved.removePrefix(PICKS))
        if (data.getString(0) != draftIdentity(ask, binding)) return null
        val rows = data.getJSONArray(2)
        val plan = AnswerPlan(ask, binding, at)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            val index = row.getInt(0)
            val step = ask.steps[index]
            val labels = row.getJSONArray(1)
            val values = (0 until labels.length()).map { labels.getString(it) }
            if (row.getBoolean(2)) {
                if (values.singleOrNull().isNullOrBlank()) return null
                plan.typed = plan.typed + index
            } else if (values.any { value -> step.options.count { it.label == value } != 1 }) return null
            plan.answers = plan.answers + (index to values)
        }
        plan.fail("These answers stayed on this phone. Check them before sending.")
        plan
    }.getOrNull()
}
