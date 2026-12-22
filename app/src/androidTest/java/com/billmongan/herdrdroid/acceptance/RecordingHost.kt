package com.billmongan.herdrdroid.acceptance

import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
import com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.draftRegionArgs
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * One agent pane on a computer that does not exist. It answers the commands the app would run over SSH,
 * applies the app's own checks before a write as the computer would, and records each write that reaches the
 * agent: "prompt:TEXT" (a message), "text:TEXT" (pasted or typed text) and one entry for each key.
 * [react] is the agent: it gets each entry and changes [screen] and [status]. A command this host does not
 * know fails, so a test never passes on a write it did not see. [other] is a second pane on the same computer, with
 * its own agent and its own record.
 */
internal class RecordingHost(val agent: String, @Volatile var screen: String, @Volatile var status: String,
                             val id: String = "p1", val other: RecordingHost? = null) : Herdr.Commands {
    override val connection: Any = Any()
    val received: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    val refused: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    val unknown: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile var react: (String) -> Unit = {}
    /** What the log reader says is running under the pane, and each subagent's own log by its file. */
    @Volatile var subagents = "[]"
    val subagentLogs = mutableMapOf<String, String>()
    /** The agents this computer can open in a new temporary pane, as its own list says it; empty: it can't open one. */
    @Volatile var agents = ""
    /** The agent's own replies so far; null for an agent whose log cannot be read, so the app shows its screen. */
    @Volatile var log: List<String>? = null
    /** How often the app has read this pane's screen. */
    @Volatile var reads = 0

    /** How long the link takes to bring this pane's screen. */
    @Volatile var linkMs = 0L
    val terminal get() = "t" + id.drop(1)
    private val panes get() = listOfNotNull(this, other).joinToString(",") { it.pane }
    private val pane: String get() = """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab","agent":"$agent",""" +
        """"agent_status":"$status","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":0}}"""
    private fun ok(out: String = "") = ExecResult(0, out, "")
    private fun refuse(exit: Int, mark: String, command: String): ExecResult {
        refused += command.takeLast(200)
        return ExecResult(exit, "$mark\n", "")
    }
    private fun got(entry: String) { received += entry; react(entry) }

    private suspend fun overLink(command: String): ExecResult {
        listOfNotNull(this, other).firstOrNull { "'pane' 'read' '${it.id}'" in command }?.let { delay(it.linkMs) }
        return run(command)
    }
    override suspend fun bulk(command: String) = overLink(command)
    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = overLink(command)

    private fun run(command: String): ExecResult {
        if (other != null && "'${other.id}'" in command) return other.run(command)
        // The check before a card's keys: the pane's occupant and the question's rows, then each key write.
        if ("herdrdroid-check" in command) CARD_CHECK.find(command)?.let { m ->
            val (occupant, digest, writes) = m.destructured
            if (occupant != occupantNow() || !cardGuardScreenMatches(screen, digest, agent))
                return refuse(CARD_CHANGED_EXIT, CARD_REFUSED_MARK, command)
            val out = StringBuilder()
            for (part in writes.split(" && ")) {
                if (part.startsWith("echo ")) { out.append(part.removePrefix("echo ")).append('\n'); continue }
                val result = write(part) ?: return unknownCommand(part)
                if (result.exit != 0) return result
                out.append(result.out)
            }
            return ok(out.toString())
        }
        // The check before a message, a terminal key or a draft action: the occupant, then what the check names.
        val passed = " && echo $OCCUPANT_PASSED_MARK && "
        if (passed in command) {
            val occupant = OCCUPANT.find(command)?.groupValues?.get(1)
            if (occupant != occupantNow()) return refuse(OCCUPANT_CHANGED_EXIT, OCCUPANT_REFUSED_MARK, command)
            val check = command.substringBefore(passed)
            val same = when {
                "def same_edge" in check -> REGION.find(command)!!.groupValues.drop(1).let { args ->
                    screen.split('\n').size == args[5].toInt() && draftRegionArgs(screen, args[3].toInt()..args[4].toInt()) == args
                }
                "hashlib.sha256(screen)" in check -> SCREEN.find(command)!!.groupValues[1] == sha256Hex(screen.toByteArray())
                else -> true
            }
            if (!same) return refuse(CARD_CHANGED_EXIT, CARD_REFUSED_MARK, command)
            val result = write(command.substringAfter(passed)) ?: return unknownCommand(command)
            return result.copy(out = OCCUPANT_PASSED_MARK + "\n" + result.out)
        }
        return when {
            "@@herdrdroid-tabs@@" in command ->
                ok("""{"result":{"panes":[$panes]}}""" + "\n@@herdrdroid-tabs@@ 0\n" + """{"result":{"tabs":[]}}""")
            command.endsWith("'pane' 'list'") -> ok("""{"result":{"panes":[$panes]}}""")
            command.endsWith("'pane' 'get' '$id'") -> ok("""{"result":{"pane":$pane}}""")
            "'pane' 'read' '$id'" in command -> { reads++; ok(screen) }
            "'plugin' 'list'" in command -> ok("""{"result":{"plugins":[]}}""")
            "def occupant():" in command -> ok()
            else -> write(command) ?: unknownCommand(command)
        }
    }

    private fun unknownCommand(command: String): ExecResult {
        unknown += command.takeLast(200)
        return ExecResult(1, "", "not on this computer")
    }

    /** One write to the agent, or null when [command] is not one. A message goes in one write with its own Enter. */
    private fun write(command: String): ExecResult? {
        PROMPT.find(command)?.let { got("prompt:" + unquote(it.groupValues[1])); return ok() }
        RUN.find(command)?.let { got("prompt:" + unquote(it.groupValues[1])); return ok() }
        val text = TEXT.find(command)
        val keys = KEYS.find(command)
        if (text == null && keys == null) return null
        text?.let { got("text:" + unquote(it.groupValues[1])) }
        keys?.let { k -> KEY.findAll(k.groupValues[1]).forEach { got(it.groupValues[1]) } }
        return ok(if (PASTED in command) PASTED else "")
    }

    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = when {
        command.endsWith("- status") || "- status --label" in command -> ok("""{"ok":true,"tmp":[]}""")
        command.endsWith("- probe") -> ok("""{"ok":true,"launcher":${agents.isNotEmpty()},"workspace":"w1","agents":[$agents],"tmp":[]}""")
        "__workcounts__" in command -> ok("""{"ok":true,"counts":{},"busy":{}}""")
        "__work__" in command ->
            ok("""{"ok":true,"procs":[],"subagents":$subagents,"tasks":[],"subagents_verified":true}""")
        // Android writes a slash in JSON with a backslash before it.
        "transcript.py" in command -> ok(subagentLogs.entries.firstOrNull { it.key in command.replace("\\/", "/") }?.value
            ?: log?.let { rows -> rows.withIndex().joinToString(",", """{"ok":true,"cur":{"off":${rows.size}},"reset":true,"items":[""", "]}") {
                (i, text) -> """{"k":"t$i","t":"text","text":"$text"}""" } }
            ?: """{"ok":false,"why":"no log"}""")
        else -> unknownCommand(command)
    }
    /** No log to follow: the app reads the screen. */
    override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int = 1

    private fun occupantNow() = cardOccupantDigest(JSONObject(pane))
    private fun unquote(quoted: String) = quoted.replace("'\\''", "'")

    private val CARD_CHECK = Regex("""(?s)'$id' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""")
    private val OCCUPANT = Regex("""'$id' '([0-9a-f]{64})' '-'""")
    private val SCREEN = Regex("""'$id' '([0-9a-f]{64})'(?: bottom)?(?: idle)? && echo""")
    private val REGION = Regex("""'([^']*)' '([^']*)' '([^']*)' '(\d+)' '(\d+)' '(\d+)' && echo""")
    private val PROMPT = Regex("""'agent' 'prompt' '$id' $Q""")
    private val RUN = Regex("""'pane' 'run' '$id' $Q""")
    private val TEXT = Regex("""'pane' 'send-text' '$id' $Q""")
    private val KEYS = Regex("""'pane' 'send-keys' '$id' ((?:'[^']+' ?)+)""")
    private val KEY = Regex("""'([^']+)'""")

    private companion object {
        const val PASTED = "@@herdrdroid-text-pasted@@"
        const val Q = """'((?:[^']|'\\'')*)'"""
    }
}
