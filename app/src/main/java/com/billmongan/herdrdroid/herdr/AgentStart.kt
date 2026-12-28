package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Starts an agent in a new tab: makes the tab in [workspace] at [cwd] (created if missing),
 * then `herdr agent start` in its pane, which returns once the agent is ready for input.
 * Returns the new pane's id. Agents started this way are not in the boot launcher.
 */
internal suspend fun Herdr.startAgent(kind: String, cwd: String, label: String, name: String, workspace: String?,
                       on: Any? = null, made: (String) -> Unit = {}): String {
    // [on]: every step on that connection or not at all, each once (2.3.2 New task).
    suspend fun read(command: String) = if (on == null) run(command) else runNow(command, 30, on)
    suspend fun write(command: String) = if (on == null) run(command) else runWrite(command, 30, on)
    val make = "mkdir -p " + shellPath(cwd)
    if (on == null) ssh.exec(make) else runWrite(make, 30, on)
    val dir = if (cwd == "~" || cwd.startsWith("~/")) {
        val ask = "printf %s \"\$HOME\""
        (if (on == null) ssh.exec(ask).out else runNow(ask, 30, on)).trim() + cwd.removePrefix("~")
    } else cwd
    if (core) {
        // A new terminal named for the helper, running the agent; hc returns its address.
        val o = JSONObject(write(hcCmd("run", "--bg", "--json", "--name", label, "--cwd", dir, agentExecutable(kind))).trim().lines().last { it.startsWith("{") })
        return o.getString("address")
    }
    // A herdr server with no workspace yet (nobody has opened the TUI there) can't make a tab:
    // make the first workspace instead and start the agent in its pane.
    var ws = workspace
    if (ws.isNullOrBlank()) {
        val list = runCatching { JSONObject(read(cmd("workspace", "list"))).getJSONObject("result").optJSONArray("workspaces") }.getOrNull()
        if (list == null || list.length() == 0) {
            val space = JSONObject(write(cmd("workspace", "create", "--cwd", dir, "--label", label)))
            val pane = space.getJSONObject("result").getJSONObject("root_pane").getString("pane_id")
            made(pane)
            delay(800)
            launchIn(pane, kind, name, on)
            return pane
        }
        ws = list.getJSONObject(0).optString("workspace_id").ifBlank { null }
    }
    val args = mutableListOf("tab", "create", "--cwd", dir, "--label", label, "--no-focus")
    if (!ws.isNullOrBlank()) args.addAll(listOf("--workspace", ws))
    val created = JSONObject(write(cmd(*args.toTypedArray())))
    val pane = created.getJSONObject("result").getJSONObject("root_pane").getString("pane_id")
    made(pane)
    delay(800)
    launchIn(pane, kind, name, on)
    return pane
}

/**
 * Starts an agent in a fresh pane.  herdr starts the kinds it knows (`agent start` waits until
 * the agent is ready); Vibe isn't one of them, so its command is typed into the pane's shell.
 */
private suspend fun Herdr.launchIn(pane: String, kind: String, name: String, on: Any?) {
    val command = if (kind in HERDR_KINDS) cmd("agent", "start", name, "--kind", kind, "--pane", pane, "--timeout", "90000")
        else cmd("pane", "run", pane, agentExecutable(kind))
    if (on == null) run(command) else runWrite(command, 100, on)
}

/** 2.3.2 New task: what [folder] is, read on [connection]. */
internal suspend fun Herdr.gitFolder(folder: String, slug: String, connection: Any): GitFolder =
    parseGitFolder(runNow(gitFolderCommand(shellPath(folder), slug), 30, connection))

/** 2.3.2 New task: the new working copy, once, on [connection]. The caller reads the exit. */
internal suspend fun Herdr.addWorkingCopy(repo: GitFolder.Repo, connection: Any, permit: WritePermit) =
    runWriteResult(addWorkingCopyCommand(repo), connection, permit, timeoutSeconds = 300)
