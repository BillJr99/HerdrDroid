package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.robolectric.Shadows.shadowOf

private val RULE = "─".repeat(80)

/** Claude Code at work or idle, its input box empty, [row] as its mode row and [helpers] rows of helper agents under it. Invented. */
internal fun claudeFrame(row: String, working: Boolean = true, helpers: Int = 9, box: String = ""): String = buildList {
    add("● Reading the sample file."); add("")
    if (working) { add("· Pondering… (13s · ↓ 1.1k tokens)"); add("") }
    add(RULE); add("❯\u00a0$box"); add(RULE)
    add("  $row · 3 background tasks" + if (working) " · esc to interrupt · ↓ to manage" else " · ↓ to manage")
    if (helpers > 0) { add(""); add("  ● main") }
    repeat(helpers) { add("  ◯ general-purpose  Sample task ${it + 1}      ${it + 1}m 5s · ↓ 2.5k tokens") }
    if (helpers > 0) add("  ↓ 1 more")
}.joinToString("\n")

/** Antigravity 1.6.1's box and status row, [mode] as its chip (none in the default mode). Invented. */
internal fun agyFrame(mode: String?, working: Boolean = true, effort: String = "high"): String = listOf(
    "  The sample answer goes on here.", "", RULE,
    // After a mode change it says so in the empty box, in grey.
    ">" + (mode?.let { " \u001B[90m${it.replaceFirstChar(Char::uppercase)} mode: a sample description (shift+tab to cycle)\u001B[39m" } ?: ""), RULE,
    (if (working) "esc to cancel" else "? for shortcuts") + " ".repeat(40) + (mode?.let { "$it · " } ?: "") + "Gemini Neon · $effort",
).joinToString("\n")

/** One agent pane on a fake herdr, for the pane controls: its status, screen, scroll and what each key press draws. */
internal class ControlRig(private val vm: AppViewModel) {
    lateinit var fake: Fake
    val server = Server(id = "fixture-c", name = "FixtureC", host = "127.0.0.1", port = 1, user = "fixc", herdrPath = "/fixture/herdr")
    private lateinit var agent: String

    fun open(agent: String, status: Status, screen: String, cycle: List<String> = emptyList(), background: Boolean = false) {
        this.agent = agent
        fake = Fake(agent, status, screen, cycle)
        field(vm, "herdr").set(vm, fake.client)
        state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED); state("locked", false)
        status(status, background)
    }

    /** Another server with a pane of the same id and session takes the screen; [back] returns to the first. */
    fun otherServer(): Fake {
        val other = Fake(agent, fake.status, fake.screen, emptyList())
        field(vm, "herdr").set(vm, other.client); state("current", server.copy(id = "fixture-d", name = "FixtureD"))
        return other
    }
    fun back() { field(vm, "herdr").set(vm, fake.client); state("current", server) }

    private fun pane(status: Status, terminal: String) = Pane("w1:p1", "w1:t1", "w1", agent, status, "", "/fixture", terminalId = terminal)

    /** The pane list and herdr now say [status], for the terminal [terminal]. */
    fun status(status: Status, background: Boolean = false, terminal: String = "t1") {
        fake.status = status
        fake.terminal = terminal
        state("panes", listOf(pane(status, terminal).copy(backgroundBusy = background)))
        idle()
    }

    fun keys() = fake.commands.count { "'send-keys'" in it }
    fun prompts() = fake.commands.filter { "'agent' 'prompt'" in it }.map { it.substringAfter("'prompt' 'w1:p1' '").substringBefore("'") }
    fun writes() = fake.commands.filter { "'agent' 'prompt'" in it || "'send-text'" in it || "'send-keys'" in it || "'run'" in it }

    fun settle(n: Int) { repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300)); idle() } }
    fun idle() { repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
    fun close() { vm.clearForTest(); shadowOf(Looper.getMainLooper()).idle() }

    class Fake(private val name: String, @Volatile var status: Status, @Volatile var screen: String, private val cycle: List<String>) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        @Volatile var scroll = 0
        @Volatile var terminal = "t1"
        /** With this set, the frame after a key is replaced by the next of the cycle once it was read so often. */
        @Volatile var redrawAfterReads = 0
        /** What a command and a key do to the pane. */
        @Volatile var onPrompt: (String) -> Unit = {}
        @Volatile var onKey: (String) -> Unit = {}
        /** A command [first] matches waits for [second], which can also fail it. */
        @Volatile var hold: Pair<(String) -> Boolean, kotlinx.coroutines.CompletableDeferred<Unit>>? = null
        /** The keys go in, and then their reply is lost. */
        @Volatile var keyReplyLost = false
        private var at = 0
        private var redrawIn = 0
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val paneJson get() = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"$name","agent_status":"${
            if (status == Status.NEEDS_YOU) "blocked" else status.name.lowercase()}","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":$scroll}}"""

        private suspend fun held(command: String): ExecResult { hold?.let { (at, until) -> if (at(command)) until.await() }; return answer(command) }

        override suspend fun bulk(command: String): ExecResult = held(command)
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = held(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = held(command)

        private fun lines(command: String) = Regex("""'--lines' '(\d+)'""").find(command)?.groupValues?.get(1)?.toInt() ?: 200

        @Synchronized private fun answer(command: String): ExecResult {
            commands += command
            return when {
                "'pane' 'list'" in command -> ok("{\"result\":{\"panes\":[$paneJson]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[{\"tab_id\":\"w1:t1\",\"label\":\"agent\"}]}}")
                "'pane' 'get' 'w1:p1'" in command -> ok("""{"result":{"pane":$paneJson}}""")
                "'--source'" in command -> {
                    if (redrawIn > 0 && --redrawIn == 0) screen = cycle[at++ % cycle.size]
                    ok(screen.lines().takeLast(lines(command)).joinToString("\n"))
                }
                "'agent' 'prompt'" in command -> { onPrompt(command.substringAfter("'prompt' 'w1:p1' '").substringBefore("'")); ok("") }
                "'send-keys'" in command -> {
                    if (cycle.isNotEmpty()) screen = cycle[at++ % cycle.size]
                    redrawIn = redrawAfterReads
                    onKey(command.substringAfter("'send-keys' 'w1:p1' '").substringBefore("'"))
                    if (keyReplyLost) throw IllegalStateException("the reply was lost")
                    ok("")
                }
                "'send-text'" in command || "'run'" in command -> ok("")
                else -> ExecResult(1, "", "not in the fake: $command")
            }
        }
        private fun ok(out: String) = ExecResult(0, out, "")
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    fun state(name: String, value: Any?) { (field(vm, "$name\$delegate").get(vm) as MutableState<Any?>).value = value }
}
