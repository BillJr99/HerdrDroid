package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.33: the approval queue on a server whose list the app can't read itself. You run the queue's own list as a "!"
 * command in a chat, and what it printed there becomes a card. Only the output record of a command that this app typed
 * counts ([printedQueue]). A list that an agent writes in a message is text and nothing else.
 */

/** One numbered request as the list printed it. [partial]: not all of the command was printed. */
internal data class PrintedAsk(
    val number: Int, val id: String, val pane: String, val age: String, val summary: String, val reason: String,
    val command: String, val cwd: String, val partial: Boolean, val masked: Boolean,
)

/**
 * The newest list in a chat with what happened to it since. [program]: the command that printed it. [outcomes]: by number,
 * how a request ended, as the tool said it. [said]: by number, why the tool did not take an answer; that request is still
 * open. [refusal]: why the last answer line was not taken at all. [broken]: the output is not a whole list, so none of it
 * is offered. [own]: false when the output can't be tied to a list that this app sent, so none of it is offered either.
 */
internal data class PrintedQueue(
    val key: String, val program: String, val rows: List<PrintedAsk>, val outcomes: Map<Int, String> = emptyMap(),
    val said: Map<Int, String> = emptyMap(), val refusal: String? = null, val broken: Boolean = false, val answers: Int = 0, val own: Boolean = true,
) {
    val open: List<PrintedAsk> get() = rows.filter { it.number !in outcomes }
}

/** By its bare name only: a path in an agent's message could name a program of the agent's own, and it would get the code. */
private val PROGRAM = Regex("""((?:[\w.-]*-)?ask-queue)(?:\s+(.*))?""")
private val ANY_QUEUE = Regex("""ask-queue(?![\w-])""")
private val HEAD = Regex("""\[(\d{1,6})]  (Q-[0-9a-f]+)  (.*?)  (\d+ (?:min|h)) ago(?:  card .*)?""")
private val COUNT = Regex("""(\d+) waiting for you\.""")
private val ANSWERED = Regex("""(\d{1,6}) (approved|denied): (Q-[0-9a-f]+, .*)""")
private val NOT_ANSWERED = Regex("""NOT answered: ((\d{1,6})\b.*)""")
private val REFUSED = Regex("""[\w.-]*ask-queue: (.+)""")
private const val PART = "    ... this is only a part."
private const val MASKED = "  A secret is masked in it"

/** Whether [command] (without its "! ") only prints an approval queue's list. */
internal fun isQueueList(command: String): Boolean =
    PROGRAM.matchEntire(command.trim())?.let { it.groupValues[2].trim().let { a -> a.isEmpty() || a == "list" } } == true

/** The requests in [out]. A command can't look like a request of its own: each of its lines is printed indented. */
internal fun parsePrinted(out: String): List<PrintedAsk> {
    val lines = out.replace("\r", "").split('\n')
    val starts = lines.indices.filter { HEAD.matches(lines[it]) }
    return starts.mapIndexed { n, at ->
        val (number, id, pane, age) = checkNotNull(HEAD.matchEntire(lines[at])).destructured
        val until = starts.getOrNull(n + 1) ?: lines.size
        val body = lines.subList(at + 1, until).takeWhile { it.isBlank() || it.startsWith("  ") }.dropLastWhile { it.isBlank() }
        val first = body.indexOfFirst { it.startsWith("    ") }.let { if (it < 0) body.size else it }
        val end = maxOf(body.indexOfLast { it.startsWith("    ") } + 1, first)
        val words = body.take(first).map { it.trim() }
        val why = words.indexOfFirst { it.startsWith("Why it asks: ") }.let { if (it < 0) words.size else it }
        PrintedAsk(number.toInt(), id, pane, age, words.take(why).joinToString(" "),
            words.drop(why).joinToString(" ").removePrefix("Why it asks: "),
            body.subList(first, end).filterNot { it.startsWith(PART) }.joinToString("\n") { it.drop(4) },
            body.drop(end).firstOrNull { it.startsWith("  in ") }?.removePrefix("  in ").orEmpty(),
            partial = body.any { it.startsWith(PART) }, masked = body.any { it.startsWith(MASKED) })
    }
}

/**
 * What this app itself sent to a chat for its list: the list line first, then each read and answer (its code masked), in
 * order. [after]: the last item that the chat held just before, or null when the chat was not open. [at]: when.
 */
internal data class PrintedRun(val program: String, val after: String?, val sent: List<String>, val at: Long)

/** The lists that this app sent, by server and pane. In memory only. */
internal class PrintedRuns {
    private val runs = mutableStateMapOf<String, PrintedRun>()
    operator fun get(server: String, pane: String): PrintedRun? = runs["$server|$pane"]

    /** [text] is about to be typed into [pane]; [last] is the chat's newest item. */
    fun typing(server: String, pane: String, text: String, last: String?, now: Long = System.currentTimeMillis()) {
        val line = text.removePrefix("!").trim()
        val (program, args) = PROGRAM.matchEntire(line)?.destructured ?: return
        val key = "$server|$pane"
        if (isQueueList(line)) runs[key] = PrintedRun(program, last, listOf(line), now)
        else runs[key]?.takeIf { it.program == program }?.let { runs[key] = it.copy(sent = it.sent + if (args.startsWith("answer ")) line.replace(CODE, "answer ***") else line) }
    }
}

private val CODE = Regex("answer [0-9]{6}")
/** How long a list can be answered from its card. */
internal const val PRINTED_MS = 10 * 60_000L

/**
 * The newest list in this chat, or null. It is offered only when [run] sent it, not long ago, and the log then holds
 * nothing of a queue but [run]'s own commands with one output each. Anything more or anything else, as an agent could
 * have put there, and none of it is ([PrintedQueue.own]).
 */
internal fun printedQueue(items: List<Item>, run: PrintedRun?, now: Long = System.currentTimeMillis()): PrintedQueue? {
    val newest = items.lastOrNull { (it as? NoteItem)?.queue != null } as? NoteItem ?: return null
    val named = items.asReversed().firstNotNullOfOrNull { i -> (i as? UserItem)?.text?.let(::queueLine)?.let { PROGRAM.matchEntire(it)?.groupValues?.get(1) } }
    fun notOwn() = (run?.program ?: named)?.let { PrintedQueue(newest.key, it, emptyList(), own = false) }
    val from = run?.after?.let { a -> items.indexOfFirst { it.key == a } } ?: -1
    if (run == null || from < 0 || now - run.at !in 0..PRINTED_MS) return notOwn()
    val left = ArrayDeque(run.sent)
    var command: String? = null
    var q: PrintedQueue? = null
    // Until the tool has printed something, there is nothing to say.
    var empty = true
    for (item in items.drop(from + 1)) {
        val ran = (item as? UserItem)?.text?.let(::queueLine)
        val out = (item as? NoteItem)?.queue
        if (ran != null) {
            // A command that was sent but never got through is passed over; one that was not sent is somebody else's.
            while (left.isNotEmpty() && left.first() != ran) left.removeFirst()
            command = left.removeFirstOrNull() ?: return notOwn()
        } else if (out != null) {
            val args = PROGRAM.matchEntire(command ?: return notOwn())?.groupValues?.get(2).orEmpty()
            if (isQueueList(command)) { q = listed(item.key, run.program, out); empty = q == null } else { empty = false; q = q?.let { told(it, args, out) } }
            command = null
        } else command = null
    }
    return q ?: if (empty) null else notOwn()
}

private fun queueLine(text: String): String? = text.takeIf { it.startsWith("! ") }?.substring(2)?.trim()?.takeIf { ANY_QUEUE.containsMatchIn(it) }

private fun listed(key: String, program: String, out: String): PrintedQueue? {
    val rows = parsePrinted(out)
    val count = out.lineSequence().mapNotNull { COUNT.matchEntire(it.trimEnd()) }.lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
    // As many as the tool counted, each number once: anything else is no whole list.
    val whole = rows.size == count && rows.distinctBy { it.number }.size == rows.size
    return if (rows.isEmpty() && count == null) null else PrintedQueue(key, program, if (whole) rows else emptyList(), broken = !whole)
}

/** [q] after the tool printed [out] for a read or an answer ([args]). */
private fun told(q: PrintedQueue, args: String, out: String): PrintedQueue {
    if (args.startsWith("show ")) {
        // The part mark can also be a line of the whole command itself.
        val full = parsePrinted(out).singleOrNull() ?: return q
        return q.copy(rows = q.rows.map { if (it.number == full.number && it.id == full.id) full.copy(partial = false) else it })
    }
    if (!args.startsWith("answer ")) return q
    val lines = out.lines().map { it.trimEnd() }
    // The tool's own words for each row, since they name what was really answered.
    val ended = lines.mapNotNull { ANSWERED.matchEntire(it) }.associate { it.groupValues[1].toInt() to it.groupValues[2].replaceFirstChar(Char::uppercase) + ": " + it.groupValues[3] }
    val said = lines.mapNotNull { NOT_ANSWERED.matchEntire(it) }.associate { it.groupValues[2].toInt() to it.groupValues[1] }
    return q.copy(outcomes = q.outcomes + ended, said = said, answers = q.answers + 1,
        refusal = if (ended.isNotEmpty() || said.isNotEmpty()) null else lines.firstNotNullOfOrNull { REFUSED.matchEntire(it)?.groupValues?.get(1) })
}

/** The one line that answers [choices] (by number, true for yes) with [code], or null when it is not complete. */
internal fun printedAnswer(q: PrintedQueue, choices: Map<Int, Boolean>, code: String): String? {
    val open = q.open.associateBy { it.number }
    if (!Regex("[0-9]{6}").matches(code) || choices.isEmpty() || q.broken || !q.own) return null
    if (choices.any { (n, yes) -> open[n].let { it == null || yes && (it.partial || it.masked) } }) return null
    fun part(word: String, yes: Boolean) = choices.filterValues { it == yes }.keys.sorted().takeIf { it.isNotEmpty() }?.joinToString(" ", "$word ")
    return "! ${q.program} answer $code " + listOfNotNull(part("yes", true), part("no", false)).joinToString(" ")
}

/** What became of an answer line, for the card. The line itself is kept nowhere. */
internal class PrintedSend {
    var busy by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    /** The "!" of a send that broke off is in the box, and it is this card's. */
    var ownBang = false
}

/**
 * Sends [line], which holds a code, once: straight into [pane]'s own "!" mode under the checks of every command, with no
 * queue row, no draft and no copy in the chat. It never waits for a busy agent, because the code runs out meanwhile.
 */
internal fun AppViewModel.sendPrintedAnswer(pane: Pane, line: String, state: PrintedSend) {
    if (state.busy) return
    if (goesBehind(pane)) { state.note = "Nothing was sent: something else waits to go to ${pane.agentName} first. Enter a new code after that."; return }
    state.busy = true
    state.note = null
    var why: Herdr.BangSend? = null
    var started = false
    runGuardedPaneWrite(cardTarget(pane.id), { result ->
        state.busy = false
        state.note = when {
            result == AppViewModel.LoginResult.SENT && why != Herdr.BangSend.UNCONFIRMED -> "Sent. What the tool says shows here."
            why == Herdr.BangSend.NOT_IDLE -> "Nothing was sent: ${pane.agentName} is busy. Enter a new code when it is done."
            why == Herdr.BangSend.DRAFT -> "Nothing was sent: there is text in ${pane.agentName}'s input box. Clear it, then enter a new code."
            why == Herdr.BangSend.BANG_LEFT -> "Nothing was answered: the connection or the screen changed. Enter a new code."
            started -> "The app can't tell whether it arrived. Look at the chat, then run the list again."
            else -> "Nothing was sent: the app couldn't check ${pane.agentName}'s input box. Enter a new code."
        }
    }) { t, allowed ->
        why = t.client.submitBangCommand(t.pane, line, t.connection, ownBang = state.ownBang, onBang = { state.ownBang = it }, typing = {
            started = true
            waiting.printed.typing(t.server, t.pane.id, line, lastItem(t.pane.id))
        }, allowed = allowed)
        val went = why == Herdr.BangSend.SENT || why == Herdr.BangSend.SUBMITTED || why == Herdr.BangSend.UNCONFIRMED
        if (went) state.ownBang = false
        went
    }
}

/** The newest item of [pane]'s chat when it is the open one and read live, else null. */
internal fun AppViewModel.lastItem(pane: String): String? = if (transcriptPaneId == pane) liveItems.lastOrNull()?.key else null
