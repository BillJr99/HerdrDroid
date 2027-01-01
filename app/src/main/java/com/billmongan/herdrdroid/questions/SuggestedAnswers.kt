package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ui.longCommand
import org.json.JSONObject

/*
 * 2.2.33: what an agent would answer to a request in the approval queue. Any agent leaves it as a small file on the
 * server, and the app only reads it. It marks a choice on the form and decides nothing: every answer still needs the
 * user's Send, and a code where the server wants one. Whoever can write the file can write any name into it, so the
 * name is only what the file says.
 */

/** One suggestion, for the request with exactly [digest]. [by] and [reason] are drawn as they are here: plain characters, on one line, and cut. */
internal data class AskHint(val digest: String, val approve: Boolean, val by: String, val reason: String, /** The name or the reason has characters that don't show or that look like others. */ val odd: Boolean, val coordinator: Boolean = false, val local: AskHint? = null, val writtenMs: Long = 0L)

/** Prints "ID file" for each of [ids] that has a plain file, each on one line. It writes nothing. */
internal fun hintsCommand(ids: List<String>): String = "sh -c " + shq(
    """cd "${'$'}HOME/.local/share/user-suggestions" 2>/dev/null || exit 0; for id; do for i in "${'$'}id" "coordinator/${'$'}id"; do """ +
        """case "${'$'}i" in coordinator/*) [ ! -L coordinator ] || continue;; esac; [ -f "${'$'}i.json" ] && [ ! -L "${'$'}i.json" ] || continue; """ +
        """printf '%s ' "${'$'}i"; case "${'$'}i" in coordinator/*) t=$(LC_ALL=C stat -c %.3Y "${'$'}i.json" 2>/dev/null || stat -f %m "${'$'}i.json" 2>/dev/null); """ +
        """case "${'$'}t" in *.[0-9][0-9][0-9]) printf '%s%s ' "${'$'}{t%.*}" "${'$'}{t#*.}";; ""|*[!0-9]*) ;; *) printf '%s000 ' "${'$'}t";; esac;; esac; head -c $HINT_BYTES "${'$'}i.json" | tr -d '\000\r\n'; echo; done; done""",
) + " suggestions " + ids.joinToString(" ", transform = ::shq)

/** The suggestions in what [hintsCommand] printed, by request. A file that is not exactly as described counts for nothing. */
internal fun parseHints(out: String, expected: Map<String, String>, invalid: (String) -> Unit = {}): Map<String, AskHint> = out.lineSequence().mapNotNull { line ->
    val file = line.substringBefore(' ')
    val id = file.removePrefix("coordinator/")
    runCatching {
        val o = JSONObject(line.hintJson())
        fun text(name: String) = (o.opt(name) as? String)?.takeIf { it.isNotBlank() }
        val by = text("by") ?: return@runCatching null
        val reason = text("reason") ?: return@runCatching null
        val approve = when (text("answer")) { "yes" -> true; "no" -> false; else -> return@runCatching null }
        if ((o.opt("v") != 1 && !(file != id && o.opt("v") == 2)) || text("id") != id || text("digest") != expected[id]) null
        else AskHint(text("digest") ?: return@runCatching null, approve, short(by, 40), short(reason, 200), odd = (by + reason).let { BangCommands.hidden(it) || BangCommands.lookAlike(it) }, coordinator = file != id, writtenMs = line.hintTime())
    }.getOrNull().also { if (it == null && file != id && id in expected) invalid(id) }?.let { id to it }
}.fold(mutableMapOf<String, AskHint>()) { hints, (id, hint) ->
    // The reader prints the local file first. Keep it if the coordinator file cannot be shown.
    hints[id] = if (hint.coordinator) hint.copy(local = hints[id]?.takeUnless { it.coordinator }) else hint
    hints
}

private fun short(text: String, most: Int): String = inertLine(text).let { if (it.length <= most) it else it.take(most - 1).trimEnd(Char::isHighSurrogate) + "…" }

/** The suggestions for [items], or null when they could not be read. */
internal suspend fun Herdr.askHints(connection: Any, items: List<AskItem>, invalid: (String) -> Unit = {}): Map<String, AskHint>? {
    if (items.isEmpty()) return emptyMap()
    val command = hintsCommand(items.take(HINTS_MOST).map { it.id })
    val r = commands?.immediate(command, HINT_SECONDS, connection) ?: ssh.execNow(command, HINT_SECONDS, connection)
    return if (r.exit == 0) parseHints(r.out, items.associate { it.id to it.digest }, invalid) else null
}

/**
 * Whether Approve may be marked for this request before the user chose it: only where the review shows all of a plain
 * command, and never for one that can't be undone, or that looks risky when the server can't tell.
 */
internal fun AskItem.approveCanBeMarked(): Boolean = !cut && !masked && MASK !in command && BangCommands.valid(command) && !longCommand(command) &&
    (undo == Undo.YES || undo == Undo.UNKNOWN && !highRisk("$command $summary"))

private const val HINT_BYTES = 4_096
private const val HINTS_MOST = 50
private const val HINT_SECONDS = 5L
