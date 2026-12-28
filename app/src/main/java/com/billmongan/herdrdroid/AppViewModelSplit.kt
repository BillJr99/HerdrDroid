package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.GitFolder
import com.billmongan.herdrdroid.herdr.gitFolder
import com.billmongan.herdrdroid.herdr.taskCardTitle
import com.billmongan.herdrdroid.herdr.taskMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun SplitPart.scope() = paths.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { it.removeSuffix("/") }

private fun SplitDraft.problem(installed: List<String>): String? {
    if (!independent) return "Confirm that the parts can start independently."
    if (parts.map { it.agent.lowercase() }.distinct().size != 3 || parts.any { it.agent !in installed })
        return "Choose three different installed agents."
    val taken = mutableListOf<String>()
    for (part in parts) {
        val paths = part.scope()
        if (part.title.isBlank() || part.deliverable.isBlank() || part.acceptance.isBlank() || paths.isEmpty())
            return "Give each part a title, deliverable, file scope and acceptance check."
        for (path in paths) {
            if (path.split('/').any { it.isBlank() || it == "." || it == ".." || it.equals(".git", true) } ||
                path.any { it.isISOControl() || it in "*?[]{}\\:~" })
                return "Give paths relative to the repository without wildcards or parent folders."
            val prefix = path.lowercase() + "/"
            if (taken.any { it.startsWith(prefix) || prefix.startsWith(it) })
                return "Choose separate files and folders for each part."
        }
        taken += paths.map { it.lowercase() + "/" }
    }
    return null
}

private fun SplitPart.message(goal: String, done: String) = taskMessage(buildString {
    appendLine("Assignment: ${title.trim()}")
    appendLine("Overall goal: $goal")
    if (done.isNotBlank()) appendLine("Overall check: $done")
    appendLine("Deliverable: ${deliverable.trim()}")
    appendLine("Work only in these paths:")
    append(scope().joinToString("\n"))
}, acceptance)

/** Read-only review. A late response must never revive a dismissed or edited proposal. */
internal fun AppViewModel.reviewSplit() {
    val t = newTask
    val draft = t.split ?: return
    if (t.checking || draft.review != null || t.steps.isNotEmpty() || !t.open) return
    t.problem = draft.problem(t.agents.orEmpty())
    if (t.problem != null) return
    val server = servers.firstOrNull { it.id == t.serverId }
    val link = newTaskLink(server?.id)
    val board = server?.let { readyBoardEndpoint(it.id) }
    if (server == null || link == null || board == null) {
        t.problem = "Connect to a server with a board before splitting this job."
        return
    }
    val (client, connection) = link
    val folder = t.folder.trim().ifEmpty { "~" }
    val goal = t.goal.trim()
    val done = t.doneWhen.trim()
    fun assignments() = draft.parts.map { it.agent to it.message(goal, done) }
    val rows = assignments()
    t.checking = true
    viewModelScope.launch {
        try {
            val plans = rows.mapIndexed { index, (agent, message) ->
                val label = "${draft.token}-${index + 1}"
                val copy = client.gitFolder(folder, label, connection)
                if (copy !is GitFolder.Repo || copy.name != label) {
                    if (t.split === draft) t.problem = (copy as? GitFolder.No)?.why ?: "A planned branch or folder already exists."
                    return@launch
                }
                NewTaskPlan(server, client, connection, agent, folder, copy, label, message, board,
                    taskCardTitle(draft.parts[index].title), message)
            }
            if (t.split !== draft || !t.open) return@launch
            if (t.serverId != server.id || t.goal.trim() != goal || t.doneWhen.trim() != done ||
                t.folder.trim().ifEmpty { "~" } != folder || assignments() != rows || draft.problem(t.agents.orEmpty()) != null ||
                newTaskLink(server.id)?.second !== connection || readyBoardEndpoint(server.id) !== board ||
                plans.map { it.copy?.head }.distinct().size != 1) {
                t.problem = "The assignments, repository or connection changed. Review again."
                return@launch
            }
            draft.review = plans
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (t.split === draft) t.problem = "Could not check the working copies. Review again."
        } finally {
            t.checking = false
        }
    }
}
