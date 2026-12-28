package com.billmongan.herdrdroid

import android.content.SharedPreferences
import android.util.Base64
import com.billmongan.herdrdroid.AppViewModel.QueuedPrompt
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.KeptAnswer
import com.billmongan.herdrdroid.store.VaultLocked
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary queued chat may steer only the original, identifiable Codex session. */
internal fun QueuedPrompt.canSteer(pane: Pane): Boolean =
    splitLabel == null && report == null && !command && pane.agent == "codex" && (steerWhenReady || occupant == null) &&
        (occupant ?: writtenFor)?.sameCardOccupant(pane) == true &&
        com.billmongan.herdrdroid.herdr.Occupant.of(pane).stable &&
        com.billmongan.herdrdroid.herdr.codexSteeringText(text)

/** The queue has no draft expiry. Commit each change before a write can start or a removal returns. */
internal class QueuedPromptStore(private val store: SharedPreferences) {
    private val key = "sealed-queue"

    @Volatile private var unreadable = false
    var returned = emptyMap<String, String>()

    fun save(rows: List<QueuedPrompt>, returned: Map<String, String> = this.returned): Boolean = runCatching {
        if (unreadable) return false
        val data = JSONArray()
        for (row in rows) {
            if (row.text.lines().any(SecretDrop::isSecretPath)) continue
            data.put(JSONObject().put("server", row.serverId).put("pane", row.paneId).put("text", row.text)
                .put("writtenFor", row.writtenFor?.identity()).put("occupant", row.occupant?.identity())
                .put("splitLabel", row.splitLabel).put("report", row.report).put("command", row.command).put("uncertain", row.mayHaveSent || row.sending || row.leaving)
                .put("sentAt", row.sentAt))
        }
        // The destination and the remaining queue change in a single sealed commit.
        if (returned.isNotEmpty()) data.put(JSONObject().put("returned", JSONObject(returned)))
        if (data.length() == 0) store.edit().remove(key).commit()
        else store.edit().putString(key, Base64.encodeToString(DraftSeal.seal(data.toString().toByteArray()), Base64.NO_WRAP)).commit()
    }.getOrDefault(false)

    fun load(): List<QueuedPrompt> = open().also { returned = it.second }.first

    /** The kept rows, and the texts that went back to a message box. [returned] is left to the main thread. */
    fun open(): Pair<List<QueuedPrompt>, Map<String, String>> = try {
        read().also { unreadable = false }
    } catch (failure: Exception) {
        // A locked phone can temporarily deny access to its key. Preserve the last good copy.
        unreadable = true
        throw failure
    }

    private fun read(): Pair<List<QueuedPrompt>, Map<String, String>> {
        val sealed = store.getString(key, null) ?: return emptyList<QueuedPrompt>() to emptyMap()
        val data = JSONArray(String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP))))
        val box = data.optJSONObject(data.length() - 1)?.optJSONObject("returned")
        val back = box?.let { saved -> saved.keys().asSequence().associateWith { saved.getString(it) } }.orEmpty()
        return List(data.length() - if (box == null) 0 else 1) { index ->
            val row = data.getJSONObject(index)
            val pane = row.getString("pane")
            val uncertain = row.getBoolean("uncertain")
            val report = row.opt("report") as? String
            // Rebuild process-local ids in order. Never restore a live write, timer or permission to retry.
            QueuedPrompt(System.nanoTime(), row.getString("server"), pane, row.getString("text"),
                writtenFor = row.optJSONObject("writtenFor")?.pane(pane), occupant = row.optJSONObject("occupant")?.pane(pane),
                command = row.getBoolean("command"), sentAt = row.optLong("sentAt"), report = report, splitLabel = row.opt("splitLabel") as? String, needsTap = report == null || uncertain, mayHaveSent = uncertain,
                note = if (uncertain) "It may have reached the agent. Check the chat before sending it again."
                    else if (report == null) "Recovered after restart. Review before sending." else null)
        } to back
    }

    /** Keep only the fields checked by sameCardOccupant and sameHarness. */
    private fun Pane.identity() = JSONObject().put("tab", tabId).put("workspace", workspaceId)
        .put("agent", agent).put("cwd", cwd).put("session", sessionId).put("terminal", terminalId)

    private fun JSONObject.pane(id: String) = Pane(id, getString("tab"), getString("workspace"),
        opt("agent") as? String, Status.UNKNOWN, "", getString("cwd"),
        sessionId = opt("session") as? String, terminalId = opt("terminal") as? String)
}

/** What was typed or queued when the app last ended, and is read off the main thread (2.3.5). For the main thread. */
internal class KeptTyped {
    var read = false
    var reading = false
    var retry = false
    /** The queue's newest save: a queued message is typed only after it. */
    var queueSave: kotlinx.coroutines.Deferred<Boolean>? = null
    /** Drafts set aside from an agent's own box, by their key. */
    val stashes = HashMap<String, String>()
}

/** [rows] is null when a queue is kept that can't be opened. */
internal class TypedThen(val rows: List<QueuedPrompt>?, val returned: Map<String, String>, val drafts: Map<String, String>,
    val lostPaths: List<String>, val answers: List<KeptAnswer>, val stashes: Map<String, String>)

/** Everything typed and kept. Throws [VaultLocked], with nothing changed, when it can't be read now. The drafts are last: reading them forgets their lost paths. */
internal fun readKeptTyped(store: SharedPreferences, queue: QueuedPromptStore): TypedThen {
    val queued = try { queue.open() } catch (e: VaultLocked) { throw e } catch (_: Exception) { null }
    val answers = KeptAnswer.load(store)
    val stashes = store.all.keys.filter { it.startsWith("stash|") }.mapNotNull { key ->
        try { key to String(DraftSeal.open(Base64.decode(store.getString(key, null), Base64.NO_WRAP))) }
        catch (e: VaultLocked) { throw e } catch (_: Exception) { null }
    }.toMap()
    val drafts = HashMap<String, String>()
    val lost = store.loadDrafts(drafts)
    return TypedThen(queued?.first, queued?.second.orEmpty(), drafts, lost, answers, stashes)
}

/** Keeps [text] under [key], sealed. False, with nothing written, when one is there already or it can't be sealed. */
internal fun SharedPreferences.stash(key: String, text: String): Boolean = runCatching {
    val sealed = Base64.encodeToString(DraftSeal.seal(text.toByteArray()), Base64.NO_WRAP)
    !contains(key) && edit().putString(key, sealed).commit()
}.getOrDefault(false)

internal fun SharedPreferences.storeDrafts(json: JSONObject) {
    val sealed = DraftSeal.seal(json.toString().toByteArray())
    edit().putString("sealed", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
}

/** Only ordinary drafts expire. Return the pane keys of any lost secret paths once. */
internal fun SharedPreferences.loadDrafts(drafts: MutableMap<String, String>): List<String> {
    return try {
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
    } catch (e: VaultLocked) {
        // Not damaged and not empty: it is read again once the key store can be used.
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}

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
