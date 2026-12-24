package com.billmongan.herdrdroid.herdr

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.3.1: what an agent changed in its folder, as assets/changes.py reads it with Git, and the comments written on its
 * lines. Nothing here changes the folder.
 */

/** Where a change stands in Git. A file can be in two of them at once. */
enum class ChangePart(val key: String, val title: String) {
    CONFLICT("conflict", "In conflict"),
    STAGED("staged", "Staged"),
    CHANGED("changed", "Not staged"),
    UNTRACKED("untracked", "New, not in Git yet"),
}

/**
 * One changed file. [id], [from] and [repo] are only for asking for its lines: the exact bytes of a name, which [path] can't
 * always show. [added] and [removed] are null where the lines were not counted.
 */
data class ChangedFile(
    val part: ChangePart, val code: String, val id: String, val path: String,
    val from: String? = null, val was: String? = null, val repo: String? = null, val kind: String? = null,
    val added: Int? = null, val removed: Int? = null, val secret: Boolean = false, val filter: Boolean = false,
) {
    val key: String get() = "${part.key}|${repo.orEmpty()}|$id"

    /** What happened to it, in a word or two. */
    val what: String get() = when {
        kind == "submodule" -> "Submodule at another commit"
        kind == "repo" -> "Another Git repository"
        part == ChangePart.CONFLICT -> "In conflict"
        part == ChangePart.UNTRACKED -> if (kind == "link") "New link" else "New"
        else -> when (code) {
            "A" -> "Added"; "D" -> "Deleted"; "R" -> "Renamed"; "C" -> "Copied"; "T" -> "Type changed"; else -> "Edited"
        }
    }

    /** "+12 −3", or why there is no such count. */
    val lines: String? get() = when {
        kind == "binary" -> "binary"
        kind == "submodule" || kind == "repo" || part == ChangePart.CONFLICT -> null
        added == null || removed == null -> "lines not counted"
        else -> "+$added −$removed"
    }
}

data class ChangeList(
    val root: String, val branch: String?, val commit: String?, val files: List<ChangedFile>,
    /** There are more than the list holds. */
    val more: Boolean = false, val notes: List<String> = emptyList(),
)

/** One line of a diff. [sign]: '+', '-', ' ', '@' (where the next part begins) or '\' (a note of Git). A number of 0 means none. */
data class DiffLine(val sign: Char, val old: Int, val new: Int, val text: String) {
    val takesComment: Boolean get() = sign == '+' || sign == '-' || sign == ' '
    val number: Int get() = if (sign == '-') old else new
}

data class FileDiff(
    val lines: List<DiffLine>, val cut: Boolean = false, val binary: Boolean = false, val secret: Boolean = false,
    val modeOld: String? = null, val modeNew: String? = null,
)

/** A comment on one line. [quote] is the line as it was shown. [removed]: [line] counts in the version before the change. */
data class LineComment(
    val fileKey: String, val path: String, val line: Int, val removed: Boolean, val quote: String, val text: String,
) {
    val key: String get() = "$fileKey|$line|$removed|$quote"
    fun isOn(file: ChangedFile, l: DiffLine): Boolean =
        l.takesComment && fileKey == file.key && line == l.number && removed == (l.sign == '-') && quote == l.text
}

/** Runs assets/changes.py ([script]) on the computer, on a channel of its own: a big folder must not hold up the chat. */
internal suspend fun Herdr.askChanges(mode: String, ask: JSONObject, script: ByteArray): String {
    val connection = connectionIdentity ?: throw HerdrError("Not connected.", -1)
    val command = "$PY -I -B -c ${shq("import sys;exec(compile(sys.stdin.buffer.read(),\"changes.py\",\"exec\"))")} $mode ${shq(ask.toString())}"
    val r = commands?.input(command, script, connection) ?: ssh.execInputNow(command, script, 40, connection)
    if (r.exit == 127) throw HerdrError("This needs Python 3, which is not on this server.", r.exit)
    if (r.out.isBlank()) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() }?.let(::redactSecrets) ?: "The server gave no answer.", r.exit)
    return r.out
}

object Changes {
    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }
    private fun JSONObject.count(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null
    private fun <T> JSONArray?.map(f: (JSONArray, Int) -> T?): List<T> = if (this == null) emptyList() else (0 until length()).mapNotNull { f(this, it) }

    /** The reply, or its reason as the error. */
    internal fun answer(json: String): JSONObject {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: throw HerdrError("The server's answer could not be read.", 0)
        if (!o.optBoolean("ok")) throw HerdrError(o.text("why") ?: "The changes could not be read.", 0)
        return o
    }

    fun list(json: String): ChangeList {
        val o = answer(json)
        return ChangeList(
            root = redactSecrets(o.optString("root")), branch = o.text("branch")?.let(::redactSecrets), commit = o.text("commit"),
            files = o.optJSONArray("files").map { a, i ->
                val f = a.getJSONObject(i)
                val part = ChangePart.entries.firstOrNull { it.key == f.optString("part") } ?: return@map null
                ChangedFile(part, f.optString("code"), f.getString("id"), redactSecrets(f.getString("path")), f.text("from"),
                    f.text("was")?.let(::redactSecrets), f.text("repo"), f.text("kind"), f.count("add"), f.count("del"),
                    f.optBoolean("secret"), f.optBoolean("filter"))
            }.distinctBy { it.key }, // 2.3.2: the screen's rows must differ; a folder named twice in .gitmodules is sent twice.
            more = o.optBoolean("more"), notes = o.optJSONArray("notes").map { a, i -> redactSecrets(a.getString(i)) }.distinct(),
        )
    }

    fun diff(json: String): FileDiff {
        val o = answer(json)
        val lines = o.optJSONArray("lines").map { a, i -> a.getJSONArray(i).let { DiffLine(it.getString(0).first(), it.getInt(1), it.getInt(2), it.getString(3)) } }
        return FileDiff(withoutSecrets(lines), o.optBoolean("cut"), o.optBoolean("binary"), o.optBoolean("secret"), o.text("mode_old"), o.text("mode_new"))
    }

    private val KEY_BEGIN = Regex("-----BEGIN [A-Z ]*PRIVATE KEY")
    private val KEY_END = Regex("-----END [A-Z ]*PRIVATE KEY")
    /** A whole line of base64, as the middle of a key is when its first line is not in the diff. */
    private val KEY_BODY = Regex("""\s*[A-Za-z0-9+/]{60,}={0,2}\s*""")

    /** Each line keeps its place, so a private key over many lines is hidden line by line. */
    private fun withoutSecrets(lines: List<DiffLine>): List<DiffLine> {
        var inKey = false
        return lines.map { l ->
            if (l.sign == '@') inKey = false
            val begins = KEY_BEGIN.containsMatchIn(l.text)
            val hidden = inKey && !begins
            if (begins) inKey = true
            if (KEY_END.containsMatchIn(l.text)) { inKey = false; return@map l.copy(text = redactSecrets(l.text)) }
            if (hidden || KEY_BODY.matches(l.text)) l.copy(text = "•••") else l.copy(text = redactSecrets(l.text))
        }
    }

    const val INTRO = "My comments on your changes:"
    private const val QUOTE_MAX = 200

    /** One comment as the agent gets it. */
    fun block(number: Int, c: LineComment): String {
        val where = if (c.removed) "line ${c.line} before the change (removed)" else "line ${c.line}"
        val quote = c.quote.trim().let { if (it.length > QUOTE_MAX) it.take(QUOTE_MAX) + "…" else it }.ifEmpty { "(empty line)" }
        return "$number. ${c.path}, $where\n> $quote\n${c.text.trim()}"
    }

    /** All comments as the one message that is shown first and then sent. */
    fun message(comments: List<LineComment>): String =
        (listOf(INTRO) + comments.mapIndexed { i, c -> block(i + 1, c) }).joinToString("\n\n")

    fun toJson(comments: List<LineComment>): String = JSONArray(comments.map {
        JSONObject().put("f", it.fileKey).put("p", it.path).put("n", it.line).put("r", it.removed).put("q", it.quote).put("t", it.text)
    }).toString()

    fun fromJson(json: String): List<LineComment> = JSONArray(json).map { a, i ->
        a.getJSONObject(i).let { LineComment(it.getString("f"), it.getString("p"), it.getInt("n"), it.getBoolean("r"), it.getString("q"), it.getString("t")) }
    }
}

/** The comments not sent yet, by server, pane and folder. They stay on the phone until they are sent or deleted. */
class ChangeComments(private val read: (String) -> String?, private val write: (String, String?) -> Unit) {
    private val states = HashMap<String, MutableState<List<LineComment>>>()

    private fun state(place: String) = states.getOrPut(place) {
        mutableStateOf(runCatching { read(place)?.let(Changes::fromJson) }.getOrNull().orEmpty())
    }

    fun of(place: String): List<LineComment> = state(place).value

    /** Saves [c], in place of the one on the same line. An empty text deletes it. */
    fun put(place: String, c: LineComment) {
        val all = of(place)
        set(place, when {
            c.text.isBlank() -> all.filterNot { it.key == c.key }
            all.any { it.key == c.key } -> all.map { if (it.key == c.key) c else it }
            else -> all + c
        })
    }

    /** Takes out just [sent]: one that was written or changed since stays. */
    fun remove(place: String, sent: List<LineComment>) = set(place, of(place) - sent.toSet())

    private fun set(place: String, list: List<LineComment>) {
        state(place).value = list
        write(place, if (list.isEmpty()) null else Changes.toJson(list))
    }

    companion object {
        fun place(server: String, pane: String, root: String) = "$server|$pane|$root"
    }
}
