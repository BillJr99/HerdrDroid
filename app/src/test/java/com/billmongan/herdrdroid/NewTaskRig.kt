package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import org.robolectric.Shadows.shadowOf

private const val BOARD_ROOT_FOR_TEST = "/fixture/board"

/** A fake server for New task: a git folder, two agents and a board. Nothing reaches a network. */
internal class NewTaskRig : Herdr.Commands {
    val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
    private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
    override var connection: Any? = Any()
    private val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
    /** Every command that changes something, in order: "copy", "folder", "tab", "agent", "card". */
    val writes = mutableListOf<String>()
    val commands = mutableListOf<String>()
    /** What a write answers, by its name; absent: it works. May throw. */
    val fail = mutableMapOf<String, () -> ExecResult>()

    init {
        vm.holdReconnectForTest()
        set("herdr", client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.WORKING, "", "/home/demo/repo", terminalId = "t1", scrollOffset = 0)))
        vm.boardConnections["fixture"] =
            AppViewModel.BoardConnection(client, connection!!, BOARD_ROOT_FOR_TEST, client.boardEndpoint(BOARD_ROOT_FOR_TEST, connection!!))
        idle()
    }

    // Drive delivery manually without letting the queue poll replace our local inventory.
    fun holdQueueForTest() = set("queueJob", kotlinx.coroutines.Job())

    private fun set(name: String, value: Any?) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)

    @Suppress("UNCHECKED_CAST")
    fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }

    fun idle() = repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(1) }

    /** The form filled in, as after the sheet's own checks. */
    fun fill(goal: String = "Fix the login", doneWhen: String = "tests pass") {
        vm.openNewTask()
        vm.newTask.kind = "claude"
        vm.newTask.folder = "/home/demo/repo"
        vm.newTask.git = com.billmongan.herdrdroid.herdr.GitFolder.Repo("/home/demo/repo", "0123456789abcdef", "task")
        vm.newTask.goal = goal
        vm.newTask.doneWhen = doneWhen
    }

    fun review() { vm.reviewNewTask(); idle() }

    fun start() { vm.startNewTask(); idle() }

    var boardRows = "[]"
    var splitServer = false
    var privateAfterStart = false
    var holdReply = "{}"
    private val splitTabs = mutableListOf<String>()

    private fun splitInventory(): String {
        if (splitTabs.isEmpty()) return PANES.replace(""""tabs":[]""", """"tabs":[{"tab_id":"t9","label":"busy"}]""")
        val panes = splitTabs.mapIndexed { i, label ->
            val agent = listOf("claude", "codex", "pi")[i]
            """{"pane_id":"p$i","workspace_id":"w1","tab_id":"t$i","agent":"$agent","agent_status":"working","cwd":"/home/demo/$label","terminal_id":"term$i","scroll":{"offset_from_bottom":0}}"""
        }
        val tabs = splitTabs.mapIndexed { i, label -> """{"tab_id":"t$i","label":"$label"}""" }
        return """{"result":{"panes":$panes}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":$tabs}}""".trimMargin()
    }

    override suspend fun bulk(command: String): ExecResult = when {
        splitServer && "bash -lc" in command -> ok("claude\ncodex\npi\n")
        splitServer && "@@herdrdroid-holds@@" in command -> ok(splitInventory() + "\n@@herdrdroid-holds@@\n$holdReply")
        "bash -lc" in command -> ok("claude\ncodex\n")
        else -> ok(PANES)
    }

    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
        commands += command
        check(expectedConnection == null || expectedConnection === connection) { "another connection" }
        val write = when {
            "git worktree add" in command -> "copy"
            command.startsWith("mkdir -p ") -> "folder"
            "'tab' 'create'" in command -> "tab"
            "'agent' 'start'" in command -> "agent"
            else -> null
        }
        if (write != null) {
            writes += write
            fail[write]?.let { return it() }
        }
        return when {
            "NOTREPO" in command -> {
                val name = Regex("job-[a-f0-9-]+-[123]").find(command)?.value ?: "fix-the-login"
                ok("GIT\n/home/demo/repo\n0123456789abcdef\n\n\n$name\n")
            }
            splitServer && write == "tab" -> {
                val id = splitTabs.size
                splitTabs += requireNotNull(Regex("job-[a-f0-9-]+-[123]").find(command)).value
                ok("""{"result":{"root_pane":{"pane_id":"p$id"}}}""")
            }
            write == "tab" -> ok("""{"result":{"root_pane":{"pane_id":"p9"}}}""")
            "'plugin' 'list'" in command ->
                ok("""{"result":{"plugins":[{"plugin_id":"herdrdroid.board","enabled":true,"plugin_root":"$BOARD_ROOT_FOR_TEST"}]}}""")
            "'pane' 'list'" in command -> ok(PANES)
            else -> ok("")
        }
    }

    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
        if (splitServer && command.endsWith(" - privacy")) {
            val names = if (privateAfterStart) """["claude"]""" else "[]"
            return ok("""{"ok":true,"agents":[],"private":$names,"tmp":[]}""")
        }
        if (splitServer && command.endsWith(" - probe")) return ok(
            """{"ok":true,"launcher":true,"agents":[{"name":"claude"},{"name":"codex"},{"name":"pi"}],"private":[],"tmp":[]}"""
        )
        if (splitServer && "board.py" in command && "list" in command) return ok("""{"ok":true,"rev":"r1","cards":$boardRows}""")
        if (!command.contains("board.py") || !command.contains("create")) return ExecResult(3, """{"ok":false}""", "")
        writes += "card"
        cards += String(input)
        fail["card"]?.let { return it() }
        return ok("""{"ok":true,"card":{"id":"c${cards.size}","title":"Fix the login","status":"doing"}}""")
    }

    val cards = mutableListOf<String>()

    private fun ok(out: String) = ExecResult(0, out, "")

    private companion object {
        val PANES = """{"result":{"panes":[{"pane_id":"p9","workspace_id":"w1","tab_id":"t9","agent":"claude",
            |"agent_status":"working","cwd":"/home/demo/fix-the-login","terminal_id":"t9","scroll":{"offset_from_bottom":0}}]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin()
    }
}
