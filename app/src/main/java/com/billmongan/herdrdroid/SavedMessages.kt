package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.RelaySecretScan
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.canonicalAgent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * A message kept to send again. In [text], `{agent}`, `{folder}` and `{date}` fill themselves in when it is used, and
 * `{{any words}}` is a blank to fill in by hand. It shows for every agent and server unless [agent] or [server] says one.
 */
internal data class SavedMessage(
    val text: String, val name: String = nameOf(text), val agent: String? = null, val server: String? = null,
    val id: String = UUID.randomUUID().toString(),
) {
    val blanks: List<String> get() = BLANK.findAll(text).map { it.groupValues[1] }.distinct().toList()

    /** The text to use; a fill-in whose value is not known stays as it is written. */
    fun fill(agentName: String?, folder: String?, now: Long, values: Map<String, String> = emptyMap()): String {
        val known = mapOf("agent" to agentName, "folder" to folder, "date" to SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now)))
        // One pass, so a value that itself holds braces is left alone.
        return ANY.replace(text) { m ->
            val blank = m.groupValues[1]
            (if (blank.isNotEmpty()) values[blank] else known[m.groupValues[2]])?.takeIf { it.isNotBlank() } ?: m.value
        }
    }

    fun fits(agent: String?, server: String?): Boolean =
        (this.agent == null || this.agent == agent?.let(::canonicalAgent)) && (this.server == null || this.server == server)

    companion object {
        private const val BLANK_PATTERN = """\{\{\s*([^}]+?)\s*\}\}"""
        private val BLANK = Regex(BLANK_PATTERN)
        private val ANY = Regex("""$BLANK_PATTERN|\{(agent|folder|date)\}""")

        /** Whether [text] still holds something that was to be filled in. */
        fun unfilled(text: String): Boolean = ANY.containsMatchIn(text)

        fun nameOf(text: String): String = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(60)
    }
}

/** The saved messages, in the order the user gave them. [read] and [write] are the app's own setting, which also holds the old snippets. */
internal class SavedMessages(read: () -> String, private val write: (String) -> Unit) {
    var all by mutableStateOf(runCatching { parse(read()) }.getOrDefault(emptyList()))
        private set

    /** The last one deleted and where it was, for Undo. */
    var deleted by mutableStateOf<Pair<SavedMessage, Int>?>(null)
        private set

    /** Adds [m], or replaces the one with its id. Returns why it was not saved, or null. */
    fun save(m: SavedMessage): String? {
        val clean = m.copy(text = m.text.trim(), name = m.name.trim().ifEmpty { SavedMessage.nameOf(m.text) })
        if (clean.text.isEmpty()) return "There is no text to save."
        if (clean.text.length > MAX) return TOO_LONG
        if (holdsSecret(clean)) return SECRET
        if (all.any { it.id != clean.id && it.text == clean.text && it.agent == clean.agent && it.server == clean.server }) return "This message is already saved."
        put(if (all.any { it.id == clean.id }) all.map { if (it.id == clean.id) clean else it } else all + clean)
        return null
    }

    /** Changes places with [other], its neighbour in the list on screen. */
    fun swap(id: String, other: String) {
        val a = all.indexOfFirst { it.id == id }
        val b = all.indexOfFirst { it.id == other }
        if (a >= 0 && b >= 0) put(all.toMutableList().also { it[a] = all[b]; it[b] = all[a] })
    }

    fun delete(id: String) {
        val at = all.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        deleted = all[at] to at
        put(all.filterNot { it.id == id })
    }

    fun undo() {
        val (m, at) = deleted ?: return
        deleted = null
        put(all.toMutableList().also { it.add(at.coerceAtMost(it.size), m) })
    }

    fun forgetDeleted() { deleted = null }

    private fun put(list: List<SavedMessage>) {
        all = list
        write(JSONArray(list.map {
            JSONObject().put("id", it.id).put("name", it.name).put("text", it.text).put("agent", it.agent).put("server", it.server)
        }).toString())
    }

    companion object {
        const val SECRET = "This looks like it holds a key, a password or another secret, so the app will not save it."

        const val MAX = 20_000
        const val TOO_LONG = "A saved message can hold up to 20,000 characters, and this one is longer."
        const val CUT = "A saved message can hold up to 20,000 characters, so only the start of this text is here."
        const val MAX_NAME = 200
        const val NAME_KEPT = "This name is longer than 200 characters, so only its start is here. It stays as it is unless you change it."
        const val NAME_TOO_LONG = "A name can hold up to 200 characters."

        fun holdsSecret(m: SavedMessage): Boolean = listOf(m.text, m.name).any { t ->
            RelaySecretScan.found(t) || t.lines().any(SecretDrop::isSecretPath)
        }

        private fun parse(json: String): List<SavedMessage> = JSONArray(json).let { a ->
            List(a.length()) { a.getJSONObject(it) }.map { o ->
                fun text(name: String) = if (o.isNull(name)) null else o.getString(name)
                // An old snippet has no id: it gets the same one at each start, so an open editor finds it again.
                val id = text("id") ?: UUID.nameUUIDFromBytes((o.getString("name") + "\n" + o.getString("text")).toByteArray()).toString()
                SavedMessage(o.getString("text"), o.getString("name"), text("agent"), text("server"), id)
            }
        }
    }
}
