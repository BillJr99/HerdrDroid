package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ssh.ExecResult
import org.json.JSONObject

/*
 * 2.2.33: the approval queue of a server. An agent whose command needs an approval files a request there and goes on
 * with other work; nothing waits on a prompt. The app reads the list, and sends a decision for exactly the request it
 * showed: every decision carries the digest of the whole request, and the server refuses it when that has changed.
 */

/** Whether what a request does can be undone, as the server says. */
internal enum class Undo { YES, NO, UNKNOWN }

/** One open request, as the server listed it. [command] is masked there; [cut]: it is not all of it. */
internal data class AskItem(
    val id: String, val digest: String, val created: Long, val expires: Long,
    val pane: String, val tab: String, val agent: String, val host: String, val cwd: String,
    val command: String, val cut: Boolean, val summary: String, val reason: String, val undo: Undo,
    /** A part of [command] is hidden, so nobody can judge it from here: never approved in the app. */
    val masked: Boolean = false,
)

/** A read of the queue: its open requests, and the server's clock (seconds). */
internal data class AskList(val now: Long, val items: List<AskItem>)

private val ASK_ID = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,63}""")
private val ASK_DIGEST = Regex("""[0-9a-fA-F]{16,128}""")

private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

/** An open request, or null for one that is decided or that the app can't decide safely. */
private fun askItem(o: JSONObject): AskItem? {
    if (o.text("status") != "open") return null
    val id = o.text("id").takeIf(ASK_ID::matches) ?: return null
    val digest = o.text("digest").takeIf(ASK_DIGEST::matches) ?: return null
    // Without a clear false the command counts as shortened, so it has to be opened in full first.
    val cut = o.opt("cut") != false
    return AskItem(
        id, digest, o.optLong("created"), o.optLong("expires"), o.text("pane"), o.text("tab"), o.text("agent"),
        o.text("host"), o.text("cwd"), o.text("command"), cut, o.text("summary").trim(), o.text("reason").trim(),
        when (o.text("undo")) { "yes" -> Undo.YES; "no" -> Undo.NO; else -> Undo.UNKNOWN },
        masked = o.has("masked") && o.opt("masked") != false,
    )
}

/** The queue's list, or null for anything that is not one. */
internal fun parseAskList(json: String): AskList? = runCatching {
    val o = JSONObject(json.trim())
    val items = o.getJSONArray("items")
    if (o.optInt("v") != 1) null else AskList(o.getLong("now"), (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let(::askItem) }.distinctBy { it.id })
}.getOrNull()

/** One request with its whole command, or null when the answer is not that. */
internal fun parseAskWhole(json: String): AskItem? = runCatching {
    val o = JSONObject(json.trim())
    if (o.optInt("v") != 1) null else askItem(o.getJSONObject("item"))
}.getOrNull()

/** What the shell answers when the server has no queue tool. */
internal const val NO_ASK_QUEUE = 127

/**
 * The tool as a shell without the user's own PATH finds it: "ask-queue", or the first program in the user's own folders
 * whose name ends in "-ask-queue"; in sh, whatever the login shell is.
 */
internal fun askQueueCommand(vararg args: String): String = "sh -c " + shq(
    """for q in "${'$'}(command -v ask-queue)" "${'$'}HOME"/.local/bin/ask-queue "${'$'}HOME"/bin/ask-queue "${'$'}HOME"/.local/bin/*-ask-queue "${'$'}HOME"/bin/*-ask-queue; do """ +
        """if [ -x "${'$'}q" ]; then exec "${'$'}q" "${'$'}@"; fi; done; exit $NO_ASK_QUEUE""",
) + " ask-queue " + args.joinToString(" ", transform = ::shq)

private suspend fun Herdr.askQueue(connection: Any, vararg args: String): ExecResult {
    val command = askQueueCommand(*args)
    return commands?.immediate(command, ASK_SECONDS, connection) ?: ssh.execNow(command, ASK_SECONDS, connection)
}

private const val ASK_SECONDS = 15L

internal suspend fun Herdr.askQueueList(connection: Any): ExecResult = askQueue(connection, "list", "--json")

internal suspend fun Herdr.askQueueShow(connection: Any, item: AskItem): ExecResult =
    askQueue(connection, "show", item.id, "--digest", item.digest, "--json")

internal suspend fun Herdr.askQueueDecide(connection: Any, item: AskItem, approve: Boolean): ExecResult =
    askQueue(connection, "decide", item.id, if (approve) "approve" else "deny", "--digest", item.digest)

private const val MASK = "[masked]"
/** Without spaces and without the lines of a box drawn around it. */
private fun String.packed() = filterNot { it.isWhitespace() || it in '\u2500'..'\u257f' }

/** Whether [screen], the rows of a card without a command of its own, holds this request's command. A short one proves nothing. */
internal fun AskItem.commandIn(screen: String): Boolean =
    command.packed().let { !cut && MASK !in it && it.length >= 8 && it in screen.packed() }

/**
 * Whether [card], a command an approval card shows, is the one of this request. The screen wraps lines, so spaces do
 * not count; a masked part stands for any text; a shortened command is the beginning of the card's.
 */
internal fun AskItem.sameCommand(card: String): Boolean {
    val mine = command.packed()
    val theirs = card.packed()
    if (mine.replace(MASK, "").isEmpty() || theirs.isEmpty()) return false
    if (MASK !in mine) return if (cut) theirs.startsWith(mine) else theirs == mine
    val parts = mine.split(MASK)
    if (!theirs.startsWith(parts.first())) return false
    var at = parts.first().length
    for (part in parts.drop(1).dropLast(1)) {
        val next = theirs.indexOf(part, at)
        if (next < 0) return false
        at = next + part.length
    }
    val last = parts.last()
    return if (cut) theirs.indexOf(last, at) >= 0 else theirs.length - last.length >= at && theirs.endsWith(last)
}
