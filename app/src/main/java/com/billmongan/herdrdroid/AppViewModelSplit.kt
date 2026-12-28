package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.tmpProbe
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

private fun AppViewModel.splitCurrent(draft: SplitDraft, plans: List<NewTaskPlan>): Boolean {
    val t = newTask
    if (!t.open || t.split !== draft || draft.review !== plans || plans.size != 3 ||
        draft.problem(t.agents.orEmpty()) != null) return false
    val link = newTaskLink(t.serverId) ?: return false
    return plans.withIndex().all { (index, plan) ->
        val row = draft.parts[index]
        plan.client === link.first && plan.connection === link.second && plan.server.id == t.serverId &&
            plan.board != null && readyBoardEndpoint(plan.server.id) === plan.board &&
            plan.folder == t.folder.trim().ifEmpty { "~" } && plan.kind == row.agent &&
            plan.message == row.message(t.goal.trim(), t.doneWhen.trim()) &&
            plan.label == "${draft.token}-${index + 1}"
    }
}

/** Only the confirmation button supplies the exact list that the user saw. */
internal fun AppViewModel.startSplit(plans: List<NewTaskPlan>) {
    val t = newTask
    val draft = t.split ?: return
    if (t.checking || t.running || t.steps.isNotEmpty() || draft.review !== plans) return
    t.checking = true
    t.problem = null
    viewModelScope.launch {
        try {
            check(splitCurrent(draft, plans)) { "The assignments or connection changed. Review again." }
            val first = plans.first()
            val installed = first.client.installedAgents()
            check(draft.problem(installed) == null) { "An assigned agent is no longer installed." }
            val policy = first.client.tmpProbe(first.connection, tmpScriptBytes()) as? TmpProbeResult.Supported
                ?: error("The server could not verify its agent policy.")
            val privateNames = policy.probe.privateAgents ?: error("The server did not confirm privacy settings.")
            val inventory = first.client.tuiPaneList(withHolds = true, fresh = true)
            check(inventory.raw == inventory.panes.size && inventory.panes.isNotEmpty() &&
                inventory.panes.all { it.holdsRead }) { "Could not verify all panes and quota holds." }
            val cards = requireNotNull(first.board).snapshot().cards
            for (plan in plans) {
                check(policy.probe.agents.any { it.name == plan.kind && !it.unknown } &&
                    privateNames.none { it.equals(plan.kind, true) || it.equals(plan.label, true) }) {
                    "The server cannot confirm that ${plan.kind} is available for public work."
                }
                check(cards.none { it.id == plan.label || it.owner == plan.label } &&
                    inventory.panes.none { it.tabLabel == plan.label || it.serverTabLabel == plan.label }) {
                    "A planned tab or card name is already in use."
                }
                check(inventory.panes.filter { it.agent.equals(plan.kind, true) }.none {
                    paneIsPrivateForReport(plan.server.id, it, policy) != false || adviceQuotaHold(plan.server.id, it)
                }) { "An assigned agent is private or on hold." }
                check(plan.client.gitFolder(plan.folder, plan.label, plan.connection) == plan.copy) {
                    "A repository or working copy changed. Review again."
                }
            }
            check(splitCurrent(draft, plans)) { "The assignments or connection changed. Review again." }
            launchParts(draft, plans)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (t.split === draft && draft.review === plans) {
                draft.review = null
                t.problem = e.message ?: "Could not check the assignments. Review again."
            }
        } finally {
            t.checking = false
        }
    }
}

/** Pasted suggestions are plain data. They never supply a server, job token or permission. */
internal fun NewTaskForm.openProposal() {
    if (!open || split != null || plan != null || checking || steps.isNotEmpty() || goal.isBlank()) return
    val rows = proposal.trim().lines().map { line -> line.split('|').map { it.trim() } }
    if (rows.size != 3 || rows.any { fields -> fields.size != 5 || fields.any { it.isBlank() || it.any(Char::isISOControl) } }) {
        problem = "Use three lines with five fields on each line."
        return
    }
    val draft = SplitDraft()
    rows.forEachIndexed { index, fields ->
        val part = draft.parts[index]
        part.title = fields[0]
        part.agent = fields[1]
        part.paths = fields[2].split(',').joinToString("\n") { it.trim() }
        part.deliverable = fields[3]
        part.acceptance = fields[4]
    }
    problem = null
    split = draft
}
