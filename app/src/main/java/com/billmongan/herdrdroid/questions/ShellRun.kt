package com.billmongan.herdrdroid.questions

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.RunAsMe
import com.billmongan.herdrdroid.herdr.SHELL_APPROVAL
import com.billmongan.herdrdroid.herdr.SHELL_FILE_MAX
import com.billmongan.herdrdroid.herdr.SHELL_UNREADABLE
import com.billmongan.herdrdroid.herdr.ShellFile
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.readShellFile
import com.billmongan.herdrdroid.herdr.runAsMe
import com.billmongan.herdrdroid.herdr.runAsMeStep
import com.billmongan.herdrdroid.herdr.scriptDiffers
import com.billmongan.herdrdroid.herdr.shellFile
import com.billmongan.herdrdroid.herdr.shellRefusal
import com.billmongan.herdrdroid.herdr.shellScript
import com.billmongan.herdrdroid.herdr.stripAnsi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One command of the form: [index] among the card's commands, and the script file it runs, with what it holds. */
internal data class ShellStep(val index: Int, val command: String, val file: ShellFile? = null, val content: String? = null)

/**
 * What the form shows. Only this runs, and only after your code. [login] is the server's user, [tool] the program that
 * checks the code, [plain] when it is one that takes the code as an argument. [odd]: characters that hide or imitate, by name; with any of them the form shows them and runs nothing.
 */
internal data class ShellAsk(val card: BangCard, val server: String, val login: String, val tool: String, val steps: List<ShellStep>,
                             val note: String? = null, val odd: List<String> = emptyList(), val plain: Boolean = false)

/** One command that was started: [state] in words, and what it printed so far, redacted. */
internal data class ShellPart(val index: Int, val command: String, val state: String, val output: String = "")

/**
 * How a run as you stands. The output stays on the phone and in memory. [terminal]: a command wants someone to answer it.
 * [stop] is there while it runs.
 */
internal data class ShellRun(val running: Boolean, val line: String, val parts: List<ShellPart> = emptyList(), val terminal: Boolean = false,
                             val stop: (() -> Unit)? = null) {
    val output: String get() = parts.joinToString("\n") { it.output }.trim('\n')
}

/** Where "Run as me" stands for a server: not turned on, there, or what is missing, as the card's button says it. */
internal enum class AsMe(val words: String = "") {
    OFF, READY, NEEDS_TOOL("Needs the code tool"), NEEDS_CODE("Set up your code"), OLD_TOOL("Update the code tool"), REFUSED(CodeState.REFUSED.words)
}

internal fun AppViewModel.asMe(serverId: String): AsMe = if (serverId !in runAsMeServers) AsMe.OFF else when (waiting.code.status[serverId]?.state) {
    null, CodeState.ASKING, CodeState.AWAY, CodeState.SET -> AsMe.READY
    // The tap says how long to wait.
    CodeState.LOCKED -> AsMe.READY
    CodeState.NO_TOOL, CodeState.NO_QUEUE -> AsMe.NEEDS_TOOL
    CodeState.NONE -> AsMe.NEEDS_CODE
    CodeState.OLD_TOOL -> AsMe.OLD_TOOL
    CodeState.REFUSED -> AsMe.REFUSED
}

/** How much of one command's output the app keeps: its end. */
private const val OUTPUT_MAX = 200_000
internal const val SHELL_UNCLEAR = "The link broke. The command may or may not have run. Check before you run it again."
internal const val SHELL_CHANGED = "The file changed since it was shown. Nothing ran. Read it again."
internal const val SHELL_WAITS = "It waits for an answer, which it can't get here. Stop it, then run it in a terminal."
private const val CHANGED_CARD = "Not run: this request was answered or has changed."
/** What a program says that wants a person at a terminal. */
private val NO_TERMINAL = Regex("""(?i)a (?:terminal|tty|password) is required|not a (?:tty|terminal)|/dev/tty|\bno tty\b|inappropriate ioctl|from a terminal""")

private class Refused(message: String) : Exception(message)

// ---- Characters that mislead ----

private val SEPARATORS = Regex("""[\n;&|()`]+""")
/** Alphabets with letters that look like Latin ones. */
private val TWINS = setOf(Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK, Character.UnicodeScript.ARMENIAN,
    Character.UnicodeScript.COPTIC, Character.UnicodeScript.CHEROKEE, Character.UnicodeScript.GEORGIAN)

private fun oddPoints(text: String): Set<Int> {
    val points = text.codePoints().toArray().toSet()
    val names = text.split(SEPARATORS).joinToString("") { part -> part.trim().split(Regex("\\s+")).firstOrNull { '=' !in it }.orEmpty() }
    val twins = names.codePoints().toArray().filterTo(HashSet()) { Character.UnicodeScript.of(it) in TWINS }
    val alike = BangCommands.lookAlike(text)
    return points.filterTo(LinkedHashSet()) { it in twins || alike && it >= 0x80 || BangCommands.hidden(String(Character.toChars(it))) }
}

/** The characters of [text] that do not show, turn the text around or pass for others: "U+202E right-to-left override". */
internal fun oddNames(text: String): List<String> = oddPoints(text).map { "U+%04X %s".format(it, Character.getName(it).orEmpty().lowercase()).trim() }

/** [text] with each of them written out as its number, as [inert] does for those that do not show. */
internal fun marked(text: String): String {
    val odd = oddPoints(text)
    if (odd.isEmpty()) return text
    return buildString { text.codePoints().forEach { if (it in odd) append("\u2039U+%04X\u203A".format(it)) else appendCodePoint(it) } }
}

// ---- The form ----

private fun AppViewModel.shellClient(card: BangCard): Pair<Herdr, Any> {
    if (locked) throw Refused("Not run: the app is locked.")
    val client = herdr.takeIf { current?.id == card.serverId && link == Link.CONNECTED }
    val connection = client?.connectionIdentity ?: throw Refused("Not run: the app isn't connected to this server.")
    return client to connection
}

/** The card as it is now, if it still asks for the same in the same place. */
private fun AppViewModel.sameCard(card: BangCard): BangCard? = bangCards.cards.firstOrNull {
    it.key == card.key && it.sameOccupant(card.pane) && it.displayed == card.displayed && it.pane.cwd == card.pane.cwd
}

/** Reads the script files and what the server says of its code tool, and puts the form together, or says why not. */
private suspend fun AppViewModel.readShellAsk(card: BangCard, note: String? = null): ShellAsk {
    val (client, connection) = shellClient(card)
    val folder = card.pane.cwd.takeIf { it.startsWith("/") } ?: throw Refused("Not run: the pane's folder is not known.")
    // The folder is part of what is agreed to: a line break in it would write lines of its own on the form.
    if (folder.any { it.isISOControl() }) throw Refused("Not run: the pane's folder has characters in its name that can't be shown.")
    val odd = LinkedHashSet(oddNames(folder))
    // The card's own server, taken before the first wait: another one can be opened meanwhile.
    val server = current?.takeIf { it.id == card.serverId } ?: throw Refused("Not run: the app isn't connected to this server.")
    val steps = card.request.steps.ifEmpty { listOf(card.request.command) }.mapIndexedNotNull { i, command ->
        if (bangCards.step(card, i) != null) return@mapIndexedNotNull null
        if (command.toByteArray().size > SHELL_FILE_MAX) throw Refused(SHELL_UNREADABLE)
        val file = shellFile(command)
        // The command itself: a script's name and arguments for its names, any other command in full.
        shellRefusal(command)?.takeIf { file == null || it == SHELL_APPROVAL }?.let { throw Refused(it) }
        odd += oddNames(command)
        if (file == null) return@mapIndexedNotNull ShellStep(i, command)
        val bytes = client.readShellFile(connection, folder, file) ?: throw Refused("Not run: ${file.path} could not be read.")
        if (bytes.size > SHELL_FILE_MAX) throw Refused(SHELL_UNREADABLE)
        val content = bytes.decodeToString()
        val bad = oddNames(content)
        if (bad.isNotEmpty())
            throw Refused("Not run: ${file.path} has characters that can't be seen or that look like other ones: ${bad.take(5).joinToString()}. Check it at the computer.")
        if (!shellScript(file, content)) throw Refused("Not run: ${file.path} is not a shell script.")
        scriptDiffers(file, content)?.let { throw Refused(it) }
        shellRefusal(content)?.let { throw Refused(it) }
        ShellStep(i, command, file, content)
    }
    if (steps.isEmpty()) throw Refused("Every command on this card has been sent.")
    // Your login may answer the queue, so an agent's text must not get there.
    if (steps.any { namesTool(it.command + "\n" + it.content.orEmpty()) })
        throw Refused(SHELL_APPROVAL)
    val code = waiting.code.check(card.serverId)
    if (code.state == CodeState.LOCKED) throw Refused("Not run: too many wrong codes. Wait ten minutes, then try again.")
    if (code.state != CodeState.SET || !code.tool.startsWith("/")) throw Refused("Not run: this needs the server's code tool. ${code.state.words}.")
    return ShellAsk(card, server.label, server.user, code.tool, steps, note, odd.toList(), code.plain)
}

/** The tap on "Run as me": it opens the form, and nothing runs yet. Only a card's own button may call this. */
internal fun AppViewModel.askShellRun(card: BangCard) {
    if (card.masked || card.request.blank != null || asMe(card.serverId) == AsMe.OFF) return
    val shown = sameCard(card) ?: return flashNote(CHANGED_CARD)
    if (bangCards.shells[card.key]?.running == true) return
    if (bangRun(shown).let { it.state == BangState.QUEUED || it.state == BangState.SENDING })
        return flashNote("It is already queued for ${card.agentName}. Stop or dismiss that first.")
    // The tap shows at once; asking the server takes a moment.
    fun say(line: String?, running: Boolean) {
        bangCards.shells = if (line == null) bangCards.shells - card.key else bangCards.shells + (card.key to ShellRun(running, line))
    }
    say("Reading the command…", true)
    viewModelScope.launch {
        try {
            val again = bangRun(shown).let { it.state == BangState.MAYBE || it.note == MAY_HAVE_RUN }
            val ask = readShellAsk(shown, MAY_HAVE_RUN.takeIf { again })
            // Dismissed meanwhile: nothing comes up.
            if (bangCards.shells[card.key] != null) { say(null, false); bangCards.shellAsk = ask }
        }
        catch (c: CancellationException) { throw c }
        catch (e: Refused) { say(e.message.orEmpty(), false) }
        catch (_: Exception) { say("Not run: the computer could not be read. Try again.", false) }
    }
}

/** What the server's program said when it did not start: the words, and whether another code may be typed. */
private fun whyNot(e: JSONObject): Pair<String, Boolean> = when (e.optString("no")) {
    "code" -> when (e.optInt("exit")) {
        7 -> CODE_NOT_TAKEN to true
        3 -> "Not run: no code is set up on this server." to false
        5 -> "Not run: the server does not take this login for the code." to false
        9 -> "Not run: too many wrong codes. Wait ten minutes, then try again." to false
        else -> "Not run: the server's code tool can't check a code this way. Update it." to false
    }
    "tool" -> "Not run: the server's code tool did not answer." to false
    "folder" -> "Not run: the folder is gone." to false
    else -> "Not run: the request did not arrive whole." to false
}

/**
 * Run on the form, with the [code] that was typed there. The code and the commands go to the server in one request; its
 * program has the code checked and starts the first command itself, so there is no moment between the two and no way past
 * the check from here. The code is in no state and no log, and in a command line only on a server with a plain code tool of
 * its own, which takes it no other way. Nothing is ever sent a second time by itself.
 */
internal fun AppViewModel.confirmShellRun(ask: ShellAsk, code: String) {
    if (bangCards.shellAsk !== ask || ask.odd.isNotEmpty() || !sixDigits(code)) return
    bangCards.shellAsk = null
    if (locked) return flashNote("Not run: the app is locked.")
    if (asMe(ask.card.serverId) == AsMe.OFF) return
    val card = sameCard(ask.card) ?: return flashNote(CHANGED_CARD)
    if (bangCards.shells[card.key]?.running == true || bangRun(card).let { it.state == BangState.QUEUED || it.state == BangState.SENDING }) return
    val total = card.request.steps.size.coerceAtLeast(1)
    val parts = ArrayList<ShellPart>()
    var stop: (() -> Unit)? = null
    fun which(i: Int) = if (total > 1) "Command ${ask.steps[i].index + 1} of $total" else "The command"
    fun say(running: Boolean, line: String, terminal: Boolean = false) {
        // Dismissed: it runs on, and there is no card to say it on.
        if (bangCards.cards.none { it.key == card.key }) return
        bangCards.shells = bangCards.shells + (card.key to ShellRun(running, line, parts.toList(), terminal, stop.takeIf { running }))
    }
    val begun = bangCards.begun(card)
    // Marked on the phone before anything is sent, so that a closed app knows it may have run.
    fun mark(i: Int) = if (total > 1) bangCards.stepDone(card, ask.steps[i].index, sure = false) else bangCards.begin(card)
    fun back(i: Int) {
        if (total > 1) bangCards.stepBack(card, ask.steps[i].index) else if (!begun) bangCards.end(card, ran = false)
    }
    say(true, "Checking the code…")
    viewModelScope.launch {
        val client: Herdr
        val connection: Any
        try {
            val now = shellClient(card)
            client = now.first
            connection = now.second
            for (step in ask.steps) if (step.file != null &&
                client.readShellFile(connection, card.pane.cwd, step.file)?.decodeToString() != step.content) {
                bangCards.shells = bangCards.shells - card.key
                bangCards.shellAsk = readShellAsk(card, SHELL_CHANGED)
                return@launch
            }
        } catch (c: CancellationException) { throw c
        } catch (e: Refused) { return@launch say(false, e.message.orEmpty())
        } catch (_: Exception) { return@launch say(false, "Not run: the computer could not be read. Try again.") }

        val run = RunAsMe(runAsMeProgram, JSONObject().put("v", 1).put("code", code).put("tool", ask.tool).put("folder", card.pane.cwd)
            .apply { if (ask.plain) put("plain", true) }
            .put("steps", JSONArray(ask.steps.map { runAsMeStep(it.command, it.file, it.content) })))
        stop = run::stop
        val permit = WritePermit { !locked }
        val events = Channel<JSONObject>(Channel.UNLIMITED)
        var exit = -1
        mark(0)
        launch {
            try { exit = client.runAsMe(connection, run, permit) { events.trySend(it) } }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { exit = -1 }
            finally { events.close() }
        }

        var i = 0
        var no: JSONObject? = null
        var ended = false
        var asks = false
        var cut = false
        val raw = StringBuilder()
        fun part(state: String, output: String) {
            val p = ShellPart(ask.steps[i].index, ask.steps[i].command, state, output)
            if (parts.lastOrNull()?.index == p.index) parts[parts.lastIndex] = p else parts += p
        }
        suspend fun printed(): String {
            val text = (if (cut) "[The start is not shown.]\n" else "") + raw
            return withContext(Dispatchers.Default) { Redact.text(stripAnsi(text)) }
        }
        suspend fun handle(e: JSONObject) {
            // Its "exit" is the code tool's, not a command's.
            if (e.has("no")) { no = e; return }
            if (e.has("out")) {
                raw.append(e.optString("out"))
                if (raw.length > OUTPUT_MAX) { raw.delete(0, raw.length - OUTPUT_MAX); cut = true }
            }
            if (e.has("cut")) raw.append("\n[Some of the output above is left out.]\n")
            if (e.has("ok")) say(true, "${which(i)} is running as you…")
            if (e.has("waits")) { asks = e.optBoolean("waits"); say(true, if (asks) SHELL_WAITS else "${which(i)} is running as you…", asks) }
            if (e.has("quiet")) say(true, "It has printed nothing for ${e.optInt("quiet")} seconds. If it waits for an answer, stop it and run it in a terminal.", terminal = true)
            if (!e.has("exit")) return
            val status = e.optInt("exit", -1)
            val stopped = e.optBoolean("stopped")
            val output = printed()
            val terminal = asks || status != 0 && !stopped && NO_TERMINAL.containsMatchIn(output)
            part(if (stopped) "stopped" else "exit code $status", output)
            DiagLog.log("command", "as me ${card.paneId} exit $status")
            val more = i < ask.steps.lastIndex
            if (total > 1) if (terminal) back(i) else bangCards.stepDone(card, ask.steps[i].index, sure = true)
            if (status != 0 || stopped) {
                ended = true
                return say(false, (if (stopped) "${which(i)} was stopped." else "${which(i)} ended with exit code $status.") +
                    (if (terminal) " It wants someone at a terminal." else "") + (if (more) " The rest did not run." else ""), terminal)
            }
            raw.setLength(0); cut = false; asks = false
            if (more && bangCards.cards.none { it.key == card.key }) {
                // Dismissed: nothing more of it starts.
                ended = true
                return run.stop()
            }
            if (more) {
                i++
                mark(i)
                run.go()
                return say(true, "${which(i)} is running as you…")
            }
            ended = true
            // The card stays with its output until you dismiss it, and its request does not come back.
            if (total == 1 || (0 until total).all { bangCards.step(card, it) == true }) bangCards.end(card, ran = true)
            say(false, (if (total > 1) "All commands ran" else "Ran") + " as you, exit code 0.")
        }
        while (true) {
            var e = events.receiveCatching().getOrNull() ?: break
            // What came together is drawn once.
            while (true) { handle(e); e = events.tryReceive().getOrNull() ?: break }
            if (!ended && raw.isNotEmpty()) {
                part("running", printed())
                bangCards.shells[card.key]?.let { bangCards.shells = bangCards.shells + (card.key to it.copy(parts = parts.toList())) }
            }
        }
        if (ended) return@launch
        DiagLog.log("command", "as me ${card.paneId} ${if (no != null || !permit.submitted) "refused" else "unclear"}")
        no?.let { n ->
            back(0)
            val (why, again) = whyNot(n)
            // The same form, for the next code.
            if (again && sameCard(card) != null) { bangCards.shells = bangCards.shells - card.key; bangCards.shellAsk = ask.copy(note = why) }
            else say(false, why)
            waiting.code.refresh(card.serverId)
            return@launch
        }
        when {
            !permit.submitted -> { back(0); say(false, "Not run: " + if (locked) "the app is locked." else "the connection broke before anything was sent.") }
            // The shell's own word that the program was never started.
            exit == 126 || exit == 127 -> { back(0); say(false, "Not run: the server has no python3, which checks the code.") }
            else -> {
                if (parts.lastOrNull()?.index == ask.steps[i].index) parts[parts.lastIndex] = parts.last().copy(state = "not known")
                say(false, "${which(i)}: $SHELL_UNCLEAR" + if (i < ask.steps.lastIndex) " The rest did not run." else "")
            }
        }
    }
}
