package com.billmongan.herdrdroid

import android.content.SharedPreferences
import android.util.Base64
import com.billmongan.herdrdroid.AppViewModel.QueuedPrompt
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.Status
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary queued chat may steer only the original, identifiable Codex session. */
internal fun QueuedPrompt.canSteer(pane: Pane): Boolean =
    !command && pane.agent == "codex" && (steerWhenReady || occupant == null) &&
        (occupant ?: writtenFor)?.sameCardOccupant(pane) == true &&
        com.billmongan.herdrdroid.herdr.Occupant.of(pane).stable &&
        com.billmongan.herdrdroid.herdr.codexSteeringText(text)

/** The queue has no draft expiry. Commit each change before a write can start or a removal returns. */
internal class QueuedPromptStore(private val store: SharedPreferences) {
    private val key = "sealed-queue"

    private var unreadable = false
    var returned = emptyMap<String, String>()

    fun save(rows: List<QueuedPrompt>): Boolean = runCatching {
        if (unreadable) return false
        val data = JSONArray()
        for (row in rows) {
            if (row.text.lines().any(SecretDrop::isSecretPath)) continue
            data.put(JSONObject().put("server", row.serverId).put("pane", row.paneId).put("text", row.text)
                .put("writtenFor", row.writtenFor?.identity()).put("occupant", row.occupant?.identity())
                .put("command", row.command).put("uncertain", row.mayHaveSent || row.sending || row.leaving)
                .put("sentAt", row.sentAt))
        }
        // The destination and the remaining queue change in a single sealed commit.
        if (returned.isNotEmpty()) data.put(JSONObject().put("returned", JSONObject(returned)))
        if (data.length() == 0) store.edit().remove(key).commit()
        else store.edit().putString(key, Base64.encodeToString(DraftSeal.seal(data.toString().toByteArray()), Base64.NO_WRAP)).commit()
    }.getOrDefault(false)

    fun load(): List<QueuedPrompt> = try {
        read().also { unreadable = false }
    } catch (failure: Exception) {
        // A locked phone can temporarily deny access to its key. Preserve the last good copy.
        unreadable = true
        throw failure
    }

    private fun read(): List<QueuedPrompt> {
        val sealed = store.getString(key, null) ?: return emptyList()
        val data = JSONArray(String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP))))
        val box = data.optJSONObject(data.length() - 1)?.optJSONObject("returned")
        returned = box?.let { saved -> saved.keys().asSequence().associateWith { saved.getString(it) } }.orEmpty()
        return List(data.length() - if (box == null) 0 else 1) { index ->
            val row = data.getJSONObject(index)
            val pane = row.getString("pane")
            val uncertain = row.getBoolean("uncertain")
            // Rebuild process-local ids in order. Never restore a live write, timer or permission to retry.
            QueuedPrompt(System.nanoTime(), row.getString("server"), pane, row.getString("text"),
                writtenFor = row.optJSONObject("writtenFor")?.pane(pane), occupant = row.optJSONObject("occupant")?.pane(pane),
                command = row.getBoolean("command"), sentAt = row.optLong("sentAt"), needsTap = true, mayHaveSent = uncertain,
                note = if (uncertain) "It may have reached the agent. Check the chat before sending it again."
                    else "Recovered after restart. Review before sending.")
        }
    }

    /** Keep only the fields checked by sameCardOccupant and sameHarness. */
    private fun Pane.identity() = JSONObject().put("tab", tabId).put("workspace", workspaceId)
        .put("agent", agent).put("cwd", cwd).put("session", sessionId).put("terminal", terminalId)

    private fun JSONObject.pane(id: String) = Pane(id, getString("tab"), getString("workspace"),
        opt("agent") as? String, Status.UNKNOWN, "", getString("cwd"),
        sessionId = opt("session") as? String, terminalId = opt("terminal") as? String)
}

internal fun SharedPreferences.storeDrafts(json: JSONObject) {
    val sealed = DraftSeal.seal(json.toString().toByteArray())
    edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
}

/** Only ordinary drafts expire. Return the pane keys of any lost secret paths once. */
internal fun SharedPreferences.loadDrafts(drafts: MutableMap<String, String>): List<String> = runCatching {
    val sealed = getString("sealed", null) ?: return emptyList()
    val json = JSONObject(String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP))))
    if (System.currentTimeMillis() - json.optLong("at") > 6 * 60 * 60_000L) {
        edit().remove("sealed").apply()
        return emptyList()
    }
    val saved = json.getJSONObject("drafts")
    saved.keys().forEach { key -> saved.optString(key).takeIf { it.isNotEmpty() }?.let { drafts[key] = it } }
    val paths = json.optJSONArray("paths")?.takeIf { it.length() > 0 } ?: return emptyList()
    json.remove("paths")
    storeDrafts(json)
    List(paths.length()) { paths.getString(it) }
}.getOrDefault(emptyList())

/** Follow edits to a returned message, including an explicit clear from the closed-pane list. */
internal fun QueuedPromptStore.followEdits(drafts: Map<String, String>, sending: Map<String, String>): Boolean {
    val next = returned.keys.mapNotNull { key ->
        (drafts[key] ?: sending[key])?.takeUnless { it.lines().any(SecretDrop::isSecretPath) }?.let { key to it }
    }.toMap()
    if (next == returned) return false
    returned = next
    return true
}

/** Freeze the expiring drafts on the UI thread, then write the snapshot after the typing delay. */
internal fun SharedPreferences.snapshotDrafts(
    drafts: Map<String, String>,
    unsent: List<Pair<String, String>>,
    paths: List<String>,
): () -> Unit {
    val ordinary = drafts.filterValues { text -> text.lines().none(SecretDrop::isSecretPath) }
    val waiting = unsent.filterNot { (_, text) -> text.lines().any(SecretDrop::isSecretPath) }
        .groupBy({ it.first }, { it.second })
    val snapshot = ordinary + waiting.mapValues { (key, texts) -> (texts + listOfNotNull(ordinary[key])).joinToString("\n") }
    return {
        runCatching {
            if (snapshot.isEmpty() && paths.isEmpty()) edit().remove("sealed").apply()
            else storeDrafts(JSONObject().put("at", System.currentTimeMillis())
                .put("drafts", JSONObject(snapshot)).put("paths", JSONArray(paths)))
        }
    }
}
