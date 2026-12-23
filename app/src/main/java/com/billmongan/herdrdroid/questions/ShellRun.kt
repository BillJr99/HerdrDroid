package com.billmongan.herdrdroid.questions

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.SHELL_APPROVAL
import com.billmongan.herdrdroid.herdr.SHELL_FILE_MAX
import com.billmongan.herdrdroid.herdr.SHELL_UNREADABLE
import com.billmongan.herdrdroid.herdr.ShellFile
import com.billmongan.herdrdroid.herdr.readShellFile
import com.billmongan.herdrdroid.herdr.runInOwnShell
import com.billmongan.herdrdroid.herdr.shellFile
import com.billmongan.herdrdroid.herdr.shellRefusal
import com.billmongan.herdrdroid.herdr.shellScript
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.ssh.CommandTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One command of a confirmation: [index] among the card's commands, and the script file it runs, with what it holds. */
internal data class ShellStep(val index: Int, val command: String, val file: ShellFile? = null, val content: String? = null)

/** What the confirmation shows. Only this runs, and only when you tap Run on it. */
internal data class ShellAsk(val card: BangCard, val server: String, val steps: List<ShellStep>, val note: String? = null)

/** How a run in your own shell stands. [output] is redacted and bounded, and stays on the phone. */
internal data class ShellRun(val running: Boolean, val line: String, val output: String = "")

private const val OUTPUT_MAX = 8_000
internal const val SHELL_UNCLEAR = "The link broke. The command may or may not have run. Check before you run it again."
internal const val SHELL_TIMEOUT = "The app stopped waiting after 10 minutes. The command may still be running on the computer."
internal const val SHELL_CHANGED = "The file changed since it was shown. Nothing ran. Read it again."

private class Refused(message: String) : Exception(message)

private fun AppViewModel.shellClient(card: BangCard): Pair<Herdr, Any> {
    if (locked) throw Refused("Not run: the app is locked.")
    val client = herdr.takeIf { current?.id == card.serverId && link == Link.CONNECTED }
    val connection = client?.connectionIdentity ?: throw Refused("Not run: the app isn't connected to this server.")
    return client to connection
}

/** Reads the script files and puts the confirmation up, or says why not. */
private suspend fun AppViewModel.readShellAsk(card: BangCard, note: String? = null): ShellAsk {
    val (client, connection) = shellClient(card)
    val folder = card.pane.cwd.takeIf { it.startsWith("/") } ?: throw Refused("Not run: the pane's folder is not known.")
    val steps = card.request.steps.ifEmpty { listOf(card.request.command) }.mapIndexedNotNull { i, command ->
        if (bangCards.step(card, i) != null) return@mapIndexedNotNull null
        val file = shellFile(command)
        // The command itself: a script's name and arguments for its names, any other command in full.
        shellRefusal(command)?.takeIf { file == null || it == SHELL_APPROVAL }?.let { throw Refused(it) }
        if (file == null) return@mapIndexedNotNull ShellStep(i, command)
        val bytes = client.readShellFile(connection, folder, file) ?: throw Refused("Not run: ${file.path} could not be read.")
        if (bytes.size > SHELL_FILE_MAX) throw Refused(SHELL_UNREADABLE)
        val content = bytes.decodeToString()
        if (BangCommands.hidden(content.replace("\r\n", "\n")) || '\r' in content || BangCommands.lookAlike(content))
            throw Refused("Not run: ${file.path} has characters that can't be seen or that look like other ones. Check it at the computer.")
        if (!shellScript(file, content)) throw Refused("Not run: ${file.path} is not a shell script.")
        shellRefusal(content)?.let { throw Refused(it) }
        ShellStep(i, command, file, content)
    }
    if (steps.isEmpty()) throw Refused("Every command on this card has been sent.")
    // Your shell may answer the queue, so an agent's text must not get there.
    if (steps.any { namesTool(it.command + "\n" + it.content.orEmpty(), approvalTool(card.serverId), codeTool(card.serverId)) })
        throw Refused("Not run: it names the tool that keeps your approvals. Answer requests on their cards.")
    return ShellAsk(card, current?.name.orEmpty(), steps, note)
}

/** The first tap on "Run in my shell": nothing runs yet. */
internal fun AppViewModel.askShellRun(card: BangCard) {
    if (card.masked || !card.runnable) return
    val shown = bangCards.cards.firstOrNull { it.key == card.key && it.sameOccupant(card.pane) && it.displayed == card.displayed && it.folder == card.folder }
        ?: return flashNote("Not run: this request was answered or has changed.")
    if (bangCards.shells[card.key]?.running == true) return
    if (bangRun(shown).let { it.state == BangState.QUEUED || it.state == BangState.SENDING })
        return flashNote("It is already queued for ${card.agentName}. Stop or dismiss that first.")
    // The tap shows at once; reading a script file takes a moment.
    fun say(line: String?, running: Boolean) {
        bangCards.shells = if (line == null) bangCards.shells - card.key else bangCards.shells + (card.key to ShellRun(running, line))
    }
    say("Reading the command…", true)
    viewModelScope.launch {
        try {
            val ask = readShellAsk(shown)
            // Dismissed meanwhile: nothing comes up.
            if (bangCards.shells[card.key] != null) { say(null, false); bangCards.shellAsk = ask }
        }
        catch (c: CancellationException) { throw c }
        catch (e: Refused) { say(e.message.orEmpty(), false) }
        catch (_: Exception) { say("Not run: the computer could not be read. Try again.", false) }
    }
}

/** Run on the confirmation: one command after the other, stopping at the first that does not end with 0. */
internal fun AppViewModel.confirmShellRun(ask: ShellAsk) {
    if (bangCards.shellAsk !== ask) return
    bangCards.shellAsk = null
    val card = bangCards.cards.firstOrNull { it.key == ask.card.key && it.sameOccupant(ask.card.pane) } ?: return flashNote("Not run: this request was answered or has changed.")
    if (bangCards.shells[card.key]?.running == true) return
    val total = card.request.steps.size.coerceAtLeast(1)
    fun say(running: Boolean, line: String, output: String = "") { bangCards.shells = bangCards.shells + (card.key to ShellRun(running, line, output)) }
    say(true, "Running in your shell…")
    viewModelScope.launch {
        var output = ""
        for (step in ask.steps) {
            val which = if (total > 1) "Command ${step.index + 1} of $total" else "The command"
            var started = false
            try {
                val (client, connection) = shellClient(card)
                if (step.file != null) {
                    val now = client.readShellFile(connection, card.pane.cwd, step.file)
                    if (now == null || now.decodeToString() != step.content) {
                        say(false, "$which did not run: its file changed.", output)
                        bangCards.shellAsk = readShellAsk(card, SHELL_CHANGED)
                        return@launch
                    }
                }
                say(true, "$which is running in your shell…", output)
                bangCards.begin(card)
                started = true
                val r = client.runInOwnShell(connection, card.pane.cwd, step.command, step.file, step.content) { !locked }
                if (r.exit == NO_CHANNEL) {
                    bangCards.end(card, ran = false)
                    return@launch say(false, "$which did not run: the computer had no free channel.", output)
                }
                output = (output + Redact.text(stripAnsi(r.out + r.err))).takeLast(OUTPUT_MAX)
                DiagLog.log("command", "shell ${card.paneId} exit ${r.exit}")
                if (r.exit < 0) throw Refused(SHELL_UNCLEAR)
                if (total > 1) bangCards.stepDone(card, step.index, sure = true)
                if (r.exit != 0) {
                    val more = step.index < total - 1
                    return@launch say(false, "$which ended with exit code ${r.exit}." + if (more) " The rest did not run." else "", output)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                DiagLog.log("command", "shell ${card.paneId} unclear")
                if (started && total > 1) bangCards.stepDone(card, step.index, sure = false)
                val why = when {
                    e is CommandTimeout -> SHELL_TIMEOUT
                    started -> SHELL_UNCLEAR
                    e is Refused -> e.message.orEmpty()
                    else -> "The computer could not be read."
                }
                return@launch say(false, "$which: $why", output)
            }
        }
        // The card stays with its output until you dismiss it, and its request does not come back.
        if ((0 until total).all { total == 1 || bangCards.step(card, it) != null }) bangCards.end(card, ran = true)
        say(false, (if (total > 1) "All commands ran" else "Ran") + " in your shell, exit code 0.", output)
    }
}
