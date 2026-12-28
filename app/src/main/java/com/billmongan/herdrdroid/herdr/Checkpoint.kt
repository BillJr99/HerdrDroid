package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 2.3.1, Undo to here: what the phone knows of the checkpoint made before one sent message. It holds no words: [words]
 * is a hash of the message, [at] the server's clock when the checkpoint was made, in ms. [id] is the checkpoint in the
 * repository at [root]; without one [why] says why there is none. [undone]: the state just before an undo to here.
 */
internal data class UndoMark(
    val server: String, val pane: String, val words: String, val at: Long,
    val id: String? = null, val root: String = "", val why: String? = null, val undone: String? = null,
)

internal object Checkpoints {
    /** As long as the server keeps them (KEEP_DAYS in checkpoint.py). */
    private const val DAYS_MS = 14 * 86_400_000L
    private const val MAX = 400
    /** The agent's log writes a message a moment after the checkpoint; its clock may round down. */
    private const val SLACK_MS = 2_000L

    const val NONE = "The app has no checkpoint for this message. It makes one for a message sent from this phone, and keeps it for 14 days."
    const val TWICE = "The same words were sent more than once, and the app can't tell which checkpoint belongs to this message."

    /** Agents' logs reflow a message, so only its letters and digits count, as for a message on its way. */
    fun words(text: String): String {
        val plain = text.filter { it.isLetterOrDigit() }.lowercase().take(200).ifEmpty { text.trim() }
        return MessageDigest.getInstance("SHA-256").digest(plain.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }

    /**
     * The mark of each of your messages in a chat, by its key. [marks] are the pane's own. A mark belongs to a message with the
     * same words only when there are as many of these messages since the checkpoint as there are marks; else [TWICE].
     */
    fun match(marks: List<UndoMark>, items: List<Item>, times: Map<String, Long>): Map<String, UndoMark> {
        val yours = items.filter { it is UserItem && !it.sending }.groupBy { words(hermesTypedTextOf((it as UserItem).text)) }
        val out = HashMap<String, UndoMark>()
        for ((words, same) in marks.sortedBy { it.at }.groupBy { it.words }) {
            val said = yours[words] ?: continue
            same.forEachIndexed { i, mark ->
                // A message without a time may be from any time.
                val since = said.filter { (times[it.key] ?: Long.MAX_VALUE) >= mark.at - SLACK_MS }
                if (since.size == same.size - i) out[since.first().key] = mark
                else since.forEach { out.putIfAbsent(it.key, mark.copy(id = null, undone = null, why = TWICE)) }
            }
        }
        return out
    }

    fun keep(marks: List<UndoMark>, now: Long): List<UndoMark> = marks.filter { now - it.at < DAYS_MS }.sortedBy { it.at }.takeLast(MAX)

    fun save(marks: List<UndoMark>): String = JSONArray(marks.map { m ->
        JSONObject().put("s", m.server).put("p", m.pane).put("w", m.words).put("t", m.at).put("i", m.id).put("r", m.root).put("n", m.why).put("u", m.undone)
    }).toString()

    fun load(text: String?): List<UndoMark> = runCatching {
        val a = JSONArray(text ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            fun at(k: String) = o.optString(k).ifEmpty { null }
            UndoMark(o.getString("s"), o.getString("p"), o.getString("w"), o.getLong("t"), at("i"), o.optString("r"), at("n"), at("u"))
        }
    }.getOrDefault(emptyList())

    /** The agents that work in [root] or below it now: an undo under their hands would mix two states. */
    fun working(panes: List<Pane>, root: String, own: String): List<Pane> =
        panes.filter { it.status == Status.WORKING && !it.agent.isNullOrBlank() && (it.id == own || inside(it, root)) }

    /** Whether another agent than [own] is in [root], busy or not: an undo takes back its changes too. */
    fun shared(panes: List<Pane>, root: String, own: String): Boolean = panes.any { it.id != own && !it.agent.isNullOrBlank() && inside(it, root) }

    private fun inside(pane: Pane, root: String) = "${pane.cwd.trimEnd('/')}/".startsWith("${root.trimEnd('/')}/")
}

/** Files of one kind in the list of what an undo changes: [names] are the first of [count]. */
internal data class UndoFiles(val count: Int, val names: List<String>)

/** What an undo would do. [plan] goes back with the tap, so only what was shown is done. [left]: what it can't bring back, and why. */
internal data class UndoLook(
    val plan: String, val changed: UndoFiles, val deleted: UndoFiles, val new: UndoFiles, val left: List<Pair<String, String>>, val leftCount: Int,
    val commits: Int, val moved: Boolean,
) {
    val nothing get() = changed.count + deleted.count + new.count == 0
}

internal data class UndoResult(val before: String, val restored: Int, val removed: Int, val failed: List<Pair<String, String>>, val failedCount: Int)

/** The server said no; the words are for the user. */
internal class CheckpointRefused(message: String) : Exception(message)

/** A name from the server as it may be shown: no secret, and nothing that breaks or turns the line. */
private fun shownName(name: String) = com.billmongan.herdrdroid.questions.marked(redactSecrets(name).map { if (it.isISOControl()) '\u00B7' else it }.joinToString(""))

private fun JSONObject.files(key: String) = getJSONObject(key).let { o ->
    val names = o.getJSONArray("names")
    UndoFiles(o.getInt("n"), (0 until names.length()).map { shownName(names.getString(it)) })
}

private fun JSONArray.pairs() = (0 until length()).map { getJSONArray(it).let { p -> shownName(p.getString(0)) to redactSecrets(p.getString(1)) } }

internal fun undoLook(o: JSONObject) = UndoLook(o.getString("plan"), o.files("changed"), o.files("deleted"), o.files("new"),
    o.getJSONObject("left").getJSONArray("names").pairs(), o.getJSONObject("left").getInt("n"), o.getInt("commits"), o.getBoolean("moved"))

internal fun undoResult(o: JSONObject) =
    UndoResult(o.getString("before"), o.getInt("restored"), o.getInt("removed"), o.getJSONArray("failed").pairs(), o.getInt("nfailed"))

/**
 * One run of assets/checkpoint.py ([program], compressed) on [connection] or not at all, on a channel of its own. The
 * request is in the command line: a folder, a checkpoint's name and a limit, never a word of the message.
 */
internal suspend fun Herdr.checkpoint(program: ByteArray, ask: JSONObject, seconds: Long, connection: Any, optional: Boolean = false): JSONObject {
    val command = "$PY -I -c 'import sys,zlib;exec(compile(zlib.decompress(sys.stdin.buffer.read()),\"checkpoint.py\",\"exec\"))' ${shq(ask.toString())}"
    val r = commands?.input(command, program, connection) ?: ssh.execInputNow(command, program, seconds, connection, optional = optional)
    // A login that prints a greeting is not the program.
    val said = r.out.lineSequence().mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.lastOrNull { it.has("ok") }
        ?: throw CheckpointRefused(if (r.exit == 127 || "python3" in r.err) "This server has no python3, which the checkpoint needs." else "The server gave no answer.")
    if (!said.getBoolean("ok")) throw CheckpointRefused(redactSecrets(said.optString("why")).ifBlank { "The server gave no reason." })
    return said
}
