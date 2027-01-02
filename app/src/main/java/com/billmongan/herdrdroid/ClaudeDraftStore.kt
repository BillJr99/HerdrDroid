package com.billmongan.herdrdroid

import android.content.Context
import android.util.Base64
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.store.VaultLocked
import org.json.JSONArray

/** Copyable words only. Use KeyWorker.save and KeyWorker.fetch so changes run in order off the UI thread. */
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
