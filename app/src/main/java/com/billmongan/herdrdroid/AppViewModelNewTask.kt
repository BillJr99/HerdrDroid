package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.board.BoardEndpoint
import com.billmongan.herdrdroid.board.BoardFailure
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.GitFolder
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.addWorkingCopy
import com.billmongan.herdrdroid.herdr.gitFolder
import com.billmongan.herdrdroid.herdr.startAgent
import com.billmongan.herdrdroid.herdr.taskCardTitle
import com.billmongan.herdrdroid.herdr.taskMessage
import com.billmongan.herdrdroid.herdr.taskSlug
import com.billmongan.herdrdroid.herdr.workingCopyLeft
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.store.Server
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class StepState(val label: String) {
    WAITING("Not started"), RUNNING("Running"), DONE("Done"), FAILED("Failed"), UNKNOWN("May have happened"),
}

internal data class TaskStep(val name: String, val state: StepState = StepState.WAITING, val detail: String = "")

/** What the review step showed: Start task does exactly this, on this connection. */
internal class NewTaskPlan(
    val server: Server, val client: Herdr, val connection: Any, val kind: String, val folder: String,
    val copy: GitFolder.Repo?, val label: String, val message: String,
    val board: BoardEndpoint?, val cardTitle: String, val cardGoal: String,
) {
    /** Where the agent starts. */
    val startIn: String get() = copy?.startIn ?: folder
}

internal class SplitPart {
    var title by mutableStateOf("")
    var agent by mutableStateOf("")
    var deliverable by mutableStateOf("")
    var paths by mutableStateOf("")
    var acceptance by mutableStateOf("")
}

internal class SplitDraft {
    val token = "job-" + UUID.randomUUID().toString().take(12)
    val parts = List(3) { SplitPart() }
    var independent by mutableStateOf(false)
    var review by mutableStateOf<List<NewTaskPlan>?>(null)
}

internal class NewTaskForm {
    var proposal by mutableStateOf("")
    var split by mutableStateOf<SplitDraft?>(null)
    var open by mutableStateOf(false)
    var serverId by mutableStateOf<String?>(null)
    var agents by mutableStateOf<List<String>?>(null)
    var kind by mutableStateOf<String?>(null)
    var folder by mutableStateOf("~")
    var goal by mutableStateOf("")
    var doneWhen by mutableStateOf("")
    var separate by mutableStateOf(true)
    var makeCard by mutableStateOf(true)
    /** What [folder] is; null while not yet checked. */
    var git by mutableStateOf<GitFolder?>(null)
    var checking by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var plan by mutableStateOf<NewTaskPlan?>(null)
    /** Empty until Start task is tapped. */
    var steps by mutableStateOf<List<TaskStep>>(emptyList())
    var running by mutableStateOf(false)
    /** After a step that did not go: what was already made. */
    var made by mutableStateOf<String?>(null)

    /**
     * dispatch-recovery-1229: stable launch IDs held for one run. A second tap, a caller that lost
     * the transient form state, or an ambiguous reply can never start the same task twice. An
     * UNKNOWN step keeps its ID held until the user deliberately leaves the run.
     */
    private val reservations = java.util.Collections.synchronizedSet<String>(hashSetOf())
    fun reserveLaunch(id: String): Boolean = id.isNotBlank() && reservations.add(id)
    fun releaseLaunch(id: String) { reservations.remove(id) }
    fun launchReserved(id: String): Boolean = reservations.contains(id)
}

private fun taskLaunchId(plan: NewTaskPlan) = "task:${plan.server.id}:${plan.label}"
internal fun jobLaunchId(token: String) = "job:$token"

internal fun AppViewModel.openNewTask() {
    val t = newTask
    t.open = true
    if (t.steps.isNotEmpty() || t.plan != null) return
    val reachable = serverStates().filter { it.reachable == true }.map { it.server.id }
    if (t.serverId !in reachable) newTaskServer(reachable.firstOrNull { it == current?.id } ?: reachable.firstOrNull())
}

internal fun AppViewModel.newTaskServer(id: String?) {
    val t = newTask
    if (t.serverId != id) t.proposal = ""
    t.serverId = id
    t.agents = null
    t.git = null
    t.problem = null
}

internal fun AppViewModel.newTaskFolder(folder: String) {
    newTask.folder = folder
    newTask.git = null
}

/** The connected client of [serverId] and its connection, or null. */
internal fun AppViewModel.newTaskLink(serverId: String?): Pair<Herdr, Any>? {
    if (serverId == null || locked || !serverLive(serverId)) return null
    val client = clientFor(serverId) ?: return null
    return client.connectionIdentity?.let { client to it }
}

internal suspend fun AppViewModel.loadNewTaskAgents() {
    val t = newTask
    val server = t.serverId ?: return
    val found = installedAgents(server)
    if (t.serverId != server) return
    t.agents = found
    if (t.kind !in found) t.kind = found.firstOrNull()
}

/** Whether the folder is a git repository, for the separate working copy switch. A read; nothing changes. */
internal suspend fun AppViewModel.checkNewTaskFolder() {
    val t = newTask
    val server = t.serverId ?: return
    val folder = t.folder.trim().ifEmpty { "~" }
    val answer = newTaskLink(server)?.let { (client, connection) ->
        try {
            client.gitFolder(folder, "task", connection)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            null
        } ?: GitFolder.No("The folder could not be checked.")
    } ?: GitFolder.No("The server is not connected.")
    if (t.serverId == server && t.folder.trim().ifEmpty { "~" } == folder) t.git = answer
}

/** Builds the review: the folder is read again for a free name. Nothing changes on the server. */
internal fun AppViewModel.reviewNewTask() {
    val t = newTask
    if (t.split != null || t.checking || t.plan != null || t.steps.isNotEmpty()) return
    val server = servers.firstOrNull { it.id == t.serverId }
    val link = newTaskLink(server?.id)
    val kind = t.kind
    if (server == null || link == null || kind == null || t.goal.isBlank()) {
        t.problem = if (link == null) "No server is connected, so there is nothing to start on." else "Give an agent and a goal."
        return
    }
    val (client, connection) = link
    // Review never drops the working copy just because the folder is not read yet.
    if (t.separate && t.git == null) {
        t.problem = "The folder is still being checked."
        return
    }
    val folder = t.folder.trim().ifEmpty { "~" }
    val goal = t.goal.trim()
    val doneWhen = t.doneWhen.trim()
    val separate = t.separate && t.git is GitFolder.Repo
    val board = if (t.makeCard) readyBoardEndpoint(server.id) else null
    t.checking = true
    t.problem = null
    viewModelScope.launch {
        try {
            val slug = taskSlug(goal)
            val copy = if (!separate) null else when (val found = client.gitFolder(folder, slug, connection)) {
                is GitFolder.Repo -> found
                is GitFolder.No -> { t.git = found; t.problem = found.why; return@launch }
            }
            // Changed while the folder was read: that review would not be of what is typed now.
            if (t.serverId != server.id || t.goal.trim() != goal || t.doneWhen.trim() != doneWhen ||
                t.folder.trim().ifEmpty { "~" } != folder || t.kind != kind) return@launch
            t.plan = NewTaskPlan(server, client, connection, kind, folder, copy, copy?.name ?: slug, taskMessage(goal, doneWhen),
                board, taskCardTitle(goal), if (doneWhen.isEmpty()) goal else "$goal\nDone when: $doneWhen")
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            t.problem = "The folder could not be checked: ${e.message ?: "the connection dropped"}."
        } finally {
            t.checking = false
        }
    }
}

private class StepNotDone(val state: StepState, message: String) : Exception(message)

/** Failed for sure only when nothing can have gone, or the server itself said no; else it may have happened. */
private fun stateOf(e: Throwable): StepState = when {
    e is StepNotDone -> e.state
    writeRefusedBeforeInput(e) || e is BoardFailure || e is HerdrError && e.exit > 0 -> StepState.FAILED
    else -> StepState.UNKNOWN
}

/** Start task: each step once, in order; the first that does not go stops the rest. Nothing is ever deleted. */
internal fun AppViewModel.startNewTask() {
    val t = newTask
    if (t.split != null) return
    val p = t.plan ?: return
    // A second tap finds the steps already there.
    if (t.steps.isNotEmpty()) return
    val launchId = taskLaunchId(p)
    if (!t.reserveLaunch(launchId)) {
        t.problem = "This task may already have started. Check the server before trying again."
        return
    }
    val now = newTaskLink(p.server.id)
    if (now == null || now.first !== p.client || now.second !== p.connection) {
        t.releaseLaunch(launchId)
        t.plan = null
        t.problem = "The connection to ${p.server.label} changed, so nothing was started. Review again."
        return
    }
    t.steps = listOfNotNull(
        TaskStep("Make the working copy").takeIf { p.copy != null }, TaskStep("Start ${p.kind}"),
        TaskStep("Make the card").takeIf { p.board != null }, TaskStep("Send the first message"),
    )
    t.running = true
    t.made = null
    viewModelScope.launch {
        val made = mutableListOf<String>()
        var index = 0
        suspend fun step(run: suspend () -> String): Boolean {
            fun set(state: StepState, detail: String) {
                t.steps = t.steps.mapIndexed { i, s -> if (i == index) s.copy(state = state, detail = detail) else s }
            }
            set(StepState.RUNNING, "")
            return try {
                if (locked) throw StepNotDone(StepState.FAILED, "The app locked, so it was not run.")
                set(StepState.DONE, run())
                index++
                true
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                set(stateOf(e), e.message ?: "The connection dropped.")
                false
            }
        }
        var pane: String? = null
        suspend fun runAll(): Boolean {
            val copy = p.copy
            if (copy != null) {
                if (!step {
                        val permit = WritePermit()
                        val r = try {
                            p.client.addWorkingCopy(copy, p.connection, permit)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: Exception) {
                            val sent = permit.submitted && !writeRefusedBeforeInput(e)
                            throw StepNotDone(if (sent) StepState.UNKNOWN else StepState.FAILED,
                                if (sent) "The connection dropped. Look for ${copy.path} on the server."
                                else "The connection to ${p.server.label} dropped before anything was sent.")
                        }
                        if (r.exit != 0) {
                            val why = r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "git stopped (exit ${r.exit})."
                            val left = workingCopyLeft(r.out, copy)
                            if (left.isNotEmpty()) made += left
                            val unsure = r.exit < 0 && r.exit != NO_CHANNEL
                            throw StepNotDone(if (unsure) StepState.UNKNOWN else StepState.FAILED,
                                if (unsure) "$why Look for ${copy.path} on the server." else why)
                        }
                        "${copy.path}, branch ${copy.name}"
                    }) return false
                made += "the working copy ${copy.path} on the new branch ${copy.name}"
            }
            var tab: String? = null
            val started = step {
                try {
                    pane = p.client.startAgent(p.kind, p.startIn, p.label, agentStartName(p.label),
                        if (p.server.id == current?.id) mainWorkspace() else null, on = p.connection, made = { tab = it })
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    if (tab == null) throw e
                    made += "the tab ${p.label}"
                    throw StepNotDone(StepState.UNKNOWN, "The tab ${p.label} was made, and the agent may be starting in it. ${e.message.orEmpty()}".trim())
                }
                "In the tab ${p.label}"
            }
            if (!started) return false
            made += "the agent in the tab ${p.label}"
            val board = p.board
            if (board != null) {
                if (!step {
                        board.create(JSONObject().put("title", p.cardTitle).put("goal", p.cardGoal).put("owner", p.label)
                            .put("status", "doing"), UUID.randomUUID().toString())
                        replayBoardEdits(p.server.id)
                        p.cardTitle
                    }) return false
                made += "the card ${p.cardTitle}"
            }
            return step {
                val id = checkNotNull(pane)
                // Only a read: without the pane's listing the queue still waits for it to be ready.
                val listed = runCatching { p.client.panesOn(p.connection) }.getOrNull()?.firstOrNull { it.id == id }
                if (!enqueue(id, p.message, onServer = p.server.id, startedPane = listed?.takeIf { it.agent != null }))
                    throw StepNotDone(StepState.FAILED, "It could not be queued.")
                "In the queue. It goes when the agent is ready."
            }
        }
        val all = runAll()
        // An uncertain step may already have launched on the computer, so its ID stays held until
        // the user leaves the run; a definite end releases it for a fresh start.
        if (all || t.steps.none { it.state == StepState.UNKNOWN }) t.releaseLaunch(launchId)
        t.running = false
        // Asked now: closing the sheet during the run means the user is busy elsewhere.
        val watching = t.open
        DiagLog.log("session", "new task with ${p.kind}: ${if (all) "started" else "stopped"}")
        if (all) {
            t.open = false
            t.goal = ""; t.doneWhen = ""; t.steps = emptyList(); t.plan = null; t.git = null
            if (watching) {
                drawerOpen = false
                val id = checkNotNull(pane)
                if (p.server.id == current?.id) { refreshPanes(); openPane(id, "new task") } else switchTo(p.server.id, id)
            } else warn("New task started: ${p.label}", null, null)
        } else t.made = if (made.isEmpty()) "The app deleted nothing." else "Already made: ${made.joinToString("; ")}. The app deleted nothing."
    }
}

/** Back from the review to the form, from the form or a finished run out of the sheet. A run goes on either way. */
internal fun AppViewModel.backNewTask() {
    val t = newTask
    when {
        t.running -> t.open = false
        // Only a stopped run is left here; the goal is kept, so it need not be typed again.
        t.steps.isNotEmpty() -> {
            t.plan?.let { t.releaseLaunch(taskLaunchId(it)) }
            t.split?.let { t.releaseLaunch(jobLaunchId(it.token)) }
            t.steps = emptyList(); t.plan = null; t.made = null; t.git = null
            t.split = null; t.proposal = ""; t.problem = null
            t.open = false
        }
        t.split?.review != null -> {
            t.split?.let { t.releaseLaunch(jobLaunchId(it.token)) }
            t.split?.review = null
        }
        t.split != null -> {
            t.split?.let { t.releaseLaunch(jobLaunchId(it.token)) }
            t.split = null
            t.proposal = ""
            t.problem = null
        }
        t.plan != null -> {
            t.plan?.let { t.releaseLaunch(taskLaunchId(it)) }
            t.plan = null
        }
        else -> t.open = false
    }
}
