package com.billmongan.herdrdroid.questions

import android.content.SharedPreferences
import android.util.Base64
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.store.VaultLocked
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.3.2: an answer typed into a question's box and not sent, kept through the app being ended. It is sealed
 * like the message box's drafts, and goes back only to the same question, on the same server, pane and occupant.
 */
internal data class KeptAnswer(
    val server: String, val paneId: String, val occupant: String, val question: String, val choiceKeys: String?, val text: String,
) {
    /** [asked] on [pane] is the question this answer was typed for. */
    fun fits(pane: Pane, asked: Prompt) = pane.id == paneId && occupantOf(pane) == occupant && questionOf(asked) == question &&
        (choiceKeys == null || choiceIn(asked) != null)

    fun choiceIn(asked: Prompt): Choice? = asked.choices.firstOrNull { it.keys == choiceKeys }

    companion object {
        private const val KEY = "answers"
        private const val MAX_AGE_MS = 6 * 60 * 60_000L

        fun occupantOf(p: Pane) = JSONArray(listOf(p.agent, p.sessionId, p.terminalId, p.tabId, p.workspaceId, p.cwd)).toString()
        fun questionOf(p: Prompt) = alertIdentity(p) + "\n" + alertOptionsSig(p.choices)

        /** Throws only [VaultLocked]: they are there, and can't be read now. */
        fun load(store: SharedPreferences): List<KeptAnswer> {
            return try {
                val sealed = store.getString(KEY, null) ?: return emptyList()
                val json = JSONObject(String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP))))
                if (System.currentTimeMillis() - json.optLong("at") > MAX_AGE_MS) return emptyList()
                val rows = json.getJSONArray("rows")
                (0 until rows.length()).map { i ->
                    val r = rows.getJSONObject(i)
                    KeptAnswer(r.getString("server"), r.getString("pane"), r.getString("occupant"), r.getString("question"),
                        r.optString("choice").takeIf { r.has("choice") }, r.getString("text"))
                }
            } catch (e: VaultLocked) { throw e } catch (_: Exception) { emptyList() }
        }

        /** Writes [rows] sealed; a phone that can't seal keeps nothing new. */
        fun save(store: SharedPreferences, rows: List<KeptAnswer>) {
            runCatching {
                if (rows.isEmpty()) return@runCatching store.edit().remove(KEY).apply()
                val json = JSONObject().put("at", System.currentTimeMillis()).put("rows", JSONArray(rows.map {
                    JSONObject().put("server", it.server).put("pane", it.paneId).put("occupant", it.occupant)
                        .put("question", it.question).putOpt("choice", it.choiceKeys).put("text", it.text)
                }))
                store.edit().putString(KEY, Base64.encodeToString(DraftSeal.seal(json.toString().toByteArray()), Base64.NO_WRAP)).apply()
            }
        }
    }
}
