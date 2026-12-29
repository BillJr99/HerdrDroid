package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.NewTaskPlan
import com.billmongan.herdrdroid.SplitDraft
import com.billmongan.herdrdroid.StepState
import com.billmongan.herdrdroid.backNewTask
import com.billmongan.herdrdroid.checkNewTaskFolder
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.herdr.GitFolder
import com.billmongan.herdrdroid.loadNewTaskAgents
import com.billmongan.herdrdroid.newTaskFolder
import com.billmongan.herdrdroid.newTaskServer
import com.billmongan.herdrdroid.reviewNewTask
import com.billmongan.herdrdroid.reviewSplit
import com.billmongan.herdrdroid.openProposal
import com.billmongan.herdrdroid.startNewTask
import com.billmongan.herdrdroid.startSplit
import com.billmongan.herdrdroid.savedSplits
import com.billmongan.herdrdroid.checkSavedSplit
import androidx.compose.runtime.produceState

/**
 * 2.3.2 New task: the form, then exactly what will happen, then each step as it goes. Everything typed and running
 * is in the view model, so turning the phone or a refresh keeps it.
 */
@Composable
internal fun NewTaskSheet(vm: AppViewModel) {
    val t = vm.newTask
    val plan = t.plan
    val split = t.split
    val assignments = split?.review
    val running = t.steps.isNotEmpty()
    FieldDialog(
        onDismissRequest = vm::backNewTask,
        title = { Text(if (running) "New task" else if (plan != null) "Check the new task" else "New task") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("new-task")) {
                ScreenToast()
                when {
                    running -> TaskSteps(vm)
                    assignments != null -> {
                        Text("Check all three assignments. You will combine the branches and run the final checks.")
                        assignments.forEachIndexed { i, assignment ->
                            Text("Part ${i + 1}")
                            TaskReview(assignment)
                        }
                    }
                    split != null -> SplitForm(vm, split)
                    plan != null -> TaskReview(plan)
                    else -> TaskForm(vm)
                }
                t.problem?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            when {
                running -> {}
                assignments != null -> Button(enabled = !t.checking, onClick = { vm.startSplit(assignments) }) {
                    Text(if (t.checking) "Checking…" else "Start three parts")
                }
                split != null -> Button(enabled = !t.checking, onClick = vm::reviewSplit) {
                    Text(if (t.checking) "Checking…" else "Review split")
                }
                plan != null -> Button(onClick = vm::startNewTask) { Text("Start task") }
                else -> Button(enabled = t.serverId != null && t.kind != null && t.goal.isNotBlank() && t.git != null && !t.checking, onClick = vm::reviewNewTask) {
                    Text(if (t.checking) "Checking…" else "Review")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = vm::backNewTask) { Text(if (running) "Close" else if (assignments != null) "Edit parts" else if (split != null) "Keep as one job" else if (plan != null) "Back" else "Cancel") }
        },
    )
}

@Composable
private fun TaskForm(vm: AppViewModel) {
    val t = vm.newTask
    val reachable = vm.serverStates().filter { it.reachable == true }.map { it.server }
    val server = reachable.firstOrNull { it.id == t.serverId }
    val live = server != null && vm.serverLive(server.id)
    val connection = server?.let { vm.clientFor(it.id)?.connectionIdentity }
    LaunchedEffect(server?.id, live, connection) {
        if (server != null) {
            vm.discoverBoard(server.id)
            vm.loadNewTaskAgents()
        }
    }
    LaunchedEffect(server?.id, live, connection, t.folder) {
        if (server != null && t.git == null) {
            kotlinx.coroutines.delay(400)
            vm.checkNewTaskFolder()
        }
    }
    LaunchedEffect(server == null, reachable.size) {
        if (server == null) reachable.firstOrNull { it.id == vm.current?.id }.let { it ?: reachable.firstOrNull() }?.let { vm.newTaskServer(it.id) }
    }
    ServerAndAgentFields(reachable, server, { vm.newTaskServer(it.id) }, t.agents, t.kind, vm.waitsForServer(t.serverId)) { t.kind = it }
    FolderField(vm, server?.id, t.folder, vm::newTaskFolder)
    OutlinedTextField(t.goal, { t.goal = it }, label = { Text("Goal") }, maxLines = 6, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(t.doneWhen, { t.doneWhen = it }, label = { Text("Done when (optional)") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
    val git = t.git
    TaskSwitch("Separate working copy", t.separate && git is GitFolder.Repo, git is GitFolder.Repo, when (git) {
        null -> "Checking the folder…"
        is GitFolder.No -> "Off: ${git.why}"
        is GitFolder.Repo -> "A new branch in a new folder beside the repository."
    }) { t.separate = it }
    if (server != null && vm.readyBoardEndpoint(server.id) != null) {
        TaskSwitch("Make a card", t.makeCard, true, "On the server's board.") { t.makeCard = it }
    }
    TextButton(enabled = t.goal.isNotBlank() && !t.checking, onClick = {
        t.problem = null
        t.split = SplitDraft()
    }) { Text("Split into three parts") }
    OutlinedTextField(t.proposal, { t.proposal = it }, label = { Text("Agent proposal") },
        supportingText = { Text("Optional. Paste three lines, each with title | agent | paths | deliverable | check. Separate paths with commas.") },
        maxLines = 5, modifier = Modifier.fillMaxWidth())
    if (t.proposal.isNotBlank()) {
        TextButton(enabled = t.goal.isNotBlank() && !t.checking, onClick = { t.openProposal() }) { Text("Review split") }
    }
    if (server != null) {
        val jobs = produceState(emptyList<String>(), server.id) { value = vm.savedSplits(server.id) }
        jobs.value.forEach { token -> key(server.id, token) {
            TextButton(enabled = !t.checking, onClick = { vm.checkSavedSplit(server.id, token) }) {
                Text("Check $token")
            }
        } }
    }
}

@Composable
private fun SplitForm(vm: AppViewModel, draft: SplitDraft) {
    val t = vm.newTask
    Text(t.goal)
    Text("The board may be visible to others. Keep private details out of these assignments.")
    Text("Choose three different agents. Each part needs its own files and must work without the other two. You combine the branches and run the final checks.")
    draft.parts.forEachIndexed { index, part -> key(part) {
        Text("Part ${index + 1}")
        OutlinedTextField(part.title, { part.title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Agent")
        if (part.agent.isNotBlank() && part.agent !in t.agents.orEmpty()) {
            Text("${part.agent} is unavailable. Choose an installed agent.", color = Palette.OrangeInk)
        }
        t.agents.orEmpty().forEach { agent -> key(agent) {
            TextButton(onClick = { part.agent = agent }) {
                Text(if (part.agent == agent) "Selected $agent" else agent)
            }
        } }
        OutlinedTextField(part.deliverable, { part.deliverable = it }, label = { Text("Deliverable") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(part.paths, { part.paths = it }, label = { Text("Files or folders, one per line") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(part.acceptance, { part.acceptance = it }, label = { Text("Acceptance check") }, modifier = Modifier.fillMaxWidth())
    } }
    TaskSwitch("Each part can start independently", draft.independent, true,
        "No part needs another part’s changes before it can start.") { draft.independent = it }

}

@Composable
private fun TaskSwitch(label: String, on: Boolean, enabled: Boolean, note: String, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) Palette.Ink else Palette.Muted)
            Text(note, color = Palette.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(on, null, enabled = enabled)
    }
}

@Composable
private fun TaskReview(plan: NewTaskPlan) {
    var n = 1
    Text("On ${plan.server.label}, in this order:", color = Palette.Muted, fontSize = 13.sp)
    val copy = plan.copy
    if (copy != null) Text("${n++}. Make a working copy at ${copy.path} on the new branch ${copy.name}, from commit ${copy.head.take(8)}.")
    if (copy?.dirty == true) Text("Changes that are not committed in the repository are not in the copy.", color = Palette.OrangeInk, fontSize = 13.sp)
    if (copy == null) Text("No working copy: the agent works in ${plan.folder} itself. The folder is made if it is missing.", color = Palette.Muted, fontSize = 13.sp)
    Text("${n++}. Start ${plan.kind} in ${plan.startIn}, in a new tab named ${plan.label}.")
    if (plan.board != null) Text("${n++}. Make the card \"${plan.cardTitle}\".")
    Text("$n. Send this first message when the agent is ready:")
    Text(plan.message, modifier = Modifier.testTag("new-task-message"))
    if (plan.message.startsWith("/") || plan.message.startsWith("!")) {
        Text("It starts with \"${plan.message.first()}\", so the agent may take it as a command.", color = Palette.OrangeInk, fontSize = 13.sp)
    }
}

@Composable
private fun TaskSteps(vm: AppViewModel) {
    val t = vm.newTask
    t.steps.forEachIndexed { i, step ->
        Column(Modifier.fillMaxWidth().testTag("new-task-step-$i").semantics(mergeDescendants = true) { stateDescription = step.state.label }) {
            Text("${step.name}: ${step.state.label}", color = when (step.state) {
                StepState.DONE -> Palette.Green
                StepState.FAILED -> Palette.Red
                StepState.UNKNOWN -> Palette.OrangeInk
                else -> Palette.Ink
            })
            if (step.detail.isNotEmpty()) Text(step.detail, color = Palette.Muted, fontSize = 13.sp)
        }
    }
    t.made?.let { Text(it, fontSize = 13.sp) }
    if (t.running) Text("This goes on if you close this.", color = Palette.Muted, fontSize = 12.sp)
}
