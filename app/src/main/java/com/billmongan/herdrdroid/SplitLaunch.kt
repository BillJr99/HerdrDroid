package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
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
    val journal = getApplication<Application>().getSharedPreferences("split-progress", Context.MODE_PRIVATE)
    check(!journal.contains(draft.token)) { "This job has already started. Check its recorded steps." }
    val ids = JSONObject()
    form.running = true
    form.steps = plans.flatMap { p ->
        listOf("Working copy", "Agent", "Card", "Message").map { TaskStep("${p.label} · $it") }
    }
    var index = 0
    fun mark(state: StepState, detail: String = "") {
        form.steps = form.steps.mapIndexed { i, step -> if (i == index) step.copy(state = state, detail = detail) else step }
    }
    suspend fun save() {
        val record = JSONObject().put("states", JSONArray(form.steps.map { it.state.name })).put("cards", ids).toString()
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
    }
}
