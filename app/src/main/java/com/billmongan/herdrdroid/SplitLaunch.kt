package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.addWorkingCopy
import com.billmongan.herdrdroid.herdr.startAgent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Persist only generated identifiers and progress, never assignment text or folder names. */
internal suspend fun AppViewModel.launchParts(draft: SplitDraft, plans: List<NewTaskPlan>) {
    val form = newTask
    val launchId = jobLaunchId(draft.token)
    val journal = getApplication<Application>().getSharedPreferences("split-progress", Context.MODE_PRIVATE)
    if (!form.reserveLaunch(launchId)) {
        form.problem = "This job has already started. Check its recorded steps."
        return
    }
    if (journal.contains(draft.token)) {
        form.releaseLaunch(launchId)
        form.problem = "This job has already started. Check its recorded steps."
        return
    }
    val ids = JSONObject()
    form.running = true
    form.steps = splitSteps(draft.token)
    var index = 0
    fun mark(state: StepState, detail: String = "") {
        form.steps = form.steps.mapIndexed { i, step -> if (i == index) step.copy(state = state, detail = detail) else step }
    }
    suspend fun save() {
        val record = JSONObject().put("server", plans.first().server.id).put("states", JSONArray(form.steps.map { it.state.name })).put("cards", ids).toString()
        check(withContext(Dispatchers.IO) { journal.edit().putString(draft.token, record).commit() }) {
            "Could not save progress. Check the server before continuing."
        }
    }
    suspend fun step(p: NewTaskPlan, action: suspend () -> String) {
        mark(StepState.RUNNING)
        save()
        check(newTaskLink(p.server.id)?.second === p.connection && readyBoardEndpoint(p.server.id) === p.board) {
            "Connection or board changed."
        }
        val detail = action()
        mark(StepState.DONE, detail)
        save()
        index++
    }
    try {
        for (p in plans) {
            val copy = requireNotNull(p.copy)
            step(p) {
                val result = p.client.addWorkingCopy(copy, p.connection, WritePermit())
                if (result.exit != 0) {
                    if (result.exit > 0) mark(StepState.FAILED, "Check ${copy.path} before retrying.")
                    error("Working copy failed. Check the folder and branch.")
                }
                copy.path
            }
            var id = ""
            step(p) {
                id = p.client.startAgent(p.kind, p.startIn, p.label, agentStartName(p.label),
                    if (p.server.id == current?.id) mainWorkspace() else null, on = p.connection)
                p.label
            }
            val recipient = splitRecipient(p.server.id, p.connection, id, p.label, p.kind)
            check(recipient.cwd == p.startIn) { "The agent is in another folder." }
            step(p) {
                val card = requireNotNull(p.board).create(JSONObject().put("title", p.cardTitle)
                    .put("goal", p.cardGoal).put("owner", p.label).put("status", "doing")
                    .put("extra", JSONObject().put("job", draft.token)), p.label)
                ids.put(p.label, card.id)
                card.id
            }
            step(p) {
                val live = splitRecipient(p.server.id, p.connection, id, p.label, p.kind)
                check(live.sameCardOccupant(recipient) && enqueue(id, p.message, onServer = p.server.id,
                    startedPane = live, splitLabel = p.label)) { "The agent changed or the message could not be queued." }
                "Queued. Check the conversation before sending again."
            }
        }
    } catch (e: Exception) {
        if (form.steps.getOrNull(index)?.state == StepState.RUNNING) mark(StepState.UNKNOWN, "Check the server before retrying.")
        form.problem = e.message ?: "Launch stopped. Check completed steps before trying again."
        if (e is CancellationException) throw e
        runCatching { save() }
    } finally {
        form.running = false
        draft.review = null
        // An uncertain step may already have made its tab or copy, so the job ID stays held until
        // the user leaves the run; a definite end releases it.
        if (form.steps.none { it.state == StepState.UNKNOWN }) form.releaseLaunch(launchId)
    }
}

private fun splitSteps(token: String) = (1..3).flatMap { index ->
    listOf("Working copy", "Agent", "Card", "Message").map { TaskStep("$token-$index · $it") }
}

private suspend fun AppViewModel.splitRecords(server: String) = withContext(Dispatchers.IO) {
    getApplication<Application>().getSharedPreferences("split-progress", Context.MODE_PRIVATE).all
        .mapNotNull { (token, value) ->
            val record = runCatching { JSONObject(value as String) }.getOrNull()
            if (record == null || record.optString("server") != server ||
                !token.matches(Regex("job-[a-f0-9]{8}-[a-f0-9]{3}"))) null else token to record
        }.toMap()
}

internal suspend fun AppViewModel.savedSplits(server: String) = splitRecords(server).keys.sorted()

/** Reading a journal never authorizes a retry, even when a server record is missing. */
internal fun AppViewModel.checkSavedSplit(server: String, token: String) {
    val form = newTask
    if (form.checking || form.running || form.serverId != server || form.split != null) return
    val endpoint = readyBoardEndpoint(server)
    form.checking = true
    form.problem = null
    viewModelScope.launch {
        try {
            val record = splitRecords(server).getValue(token)
            val states = record.getJSONArray("states")
            val ids = record.getJSONObject("cards")
            val cards = try {
                endpoint?.snapshot()?.cards?.filter { it.data.optJSONObject("extra")?.optString("job") == token }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!form.open || form.serverId != server || form.split != null || locked) return@launch
            val currentCards = cards?.takeIf { readyBoardEndpoint(server) === endpoint }
            form.steps = splitSteps(token).mapIndexed { index, step ->
                val label = "$token-${index / 4 + 1}"
                val saved = StepState.valueOf(states.getString(index))
                val state = if (saved == StepState.RUNNING) StepState.UNKNOWN else saved
                val card = currentCards?.singleOrNull {
                    it.owner == label && (!ids.has(label) || ids.getString(label) == it.id)
                }
                when {
                    index % 4 == 2 && card != null -> {
                        val note = card.notes.lastOrNull()?.optString("text").orEmpty()
                        step.copy(state = StepState.DONE, detail = "${card.title} · ${card.status}" +
                            if (note.isBlank()) "" else "\n$note")
                    }
                    index % 4 == 3 && queued.any { it.serverId == server && it.splitLabel == label } ->
                        step.copy(state = state, detail = "Still in the message queue.")
                    index % 4 == 3 && state == StepState.DONE ->
                        step.copy(state = StepState.UNKNOWN, detail = "Check the conversation before sending again.")
                    else -> step.copy(state = state)
                }
            }
            form.made = (if (currentCards == null) "Board unavailable. Showing saved progress. " else "") +
                "Check Waiting on you for questions. Combine the branches and run the final checks yourself."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            form.problem = "Could not read saved progress. Check the server before retrying."
        } finally {
            form.checking = false
        }
    }
}
