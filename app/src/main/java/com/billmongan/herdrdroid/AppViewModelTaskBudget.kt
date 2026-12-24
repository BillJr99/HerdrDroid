package com.billmongan.herdrdroid

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.BudgetReading
import com.billmongan.herdrdroid.herdr.BudgetState
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TaskBudget
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.budgetPercent
import com.billmongan.herdrdroid.herdr.budgetReadings
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.herdr.stopKeys
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.store.AppPrefs
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 2.3.2: the saved per task limits. Every change goes through here, also the notification's Leave stopped, so the
 * screen reads the same thing the checks do.
 */
internal object TaskBudgets {
    private var changes by mutableStateOf(0)

    fun all(prefs: AppPrefs): Map<String, TaskBudget> {
        changes
        return TaskBudget.parse(prefs.taskBudgets)
    }

    fun put(prefs: AppPrefs, key: String, budget: TaskBudget?) {
        val all = TaskBudget.parse(prefs.taskBudgets)
        prefs.taskBudgets = TaskBudget.toJson(if (budget == null) all - key else all + (key to budget))
        changes++
    }

    fun forget(prefs: AppPrefs, serverId: String) = all(prefs).keys.filter { it.startsWith("$serverId|") }.forEach { put(prefs, it, null) }

    fun key(serverId: String, paneId: String) = "$serverId|$paneId"

    /** The notification's Leave stopped, with or without the app open behind it. */
    fun leave(context: Context, serverId: String, paneId: String) {
        put(AppPrefs(context), key(serverId, paneId), null)
        Notify.clearBudget(context, serverId, paneId)
    }
}

private const val CHECK_EVERY_MS = 5_000L

internal fun AppViewModel.taskBudget(paneId: String): TaskBudget? =
    current?.id?.let { TaskBudgets.all(prefs)[TaskBudgets.key(it, paneId)] }

/** The windows [pane]'s agent reports now; empty when it reports none. */
internal fun AppViewModel.budgetWindows(pane: Pane): List<BudgetReading> {
    if (!showQuotas) return emptyList()
    val usage = quotaFor(pane)
    val model = modelLine(pane.id)
    return budgetReadings(usage, shownPaneQuota(usage, pane, model), model, System.currentTimeMillis())
}

/** Why no limit can be set on [pane], or null. */
internal fun AppViewModel.budgetBlocked(pane: Pane): String? = when {
    !showQuotas -> "Usage readings are turned off in Settings"
    budgetWindows(pane).isEmpty() -> "This agent does not report its quota"
    else -> null
}

/** Sets or replaces the limit on [paneId]; false when what is read now doesn't allow it. */
internal fun AppViewModel.setTaskBudget(paneId: String, window: String, more: Int): Boolean {
    val server = current?.id ?: return false
    val pane = pane(paneId) ?: return false
    val budget = TaskBudget.set(pane, budgetWindows(pane).firstOrNull { it.window == window }, more) ?: return false
    TaskBudgets.put(prefs, TaskBudgets.key(server, paneId), budget)
    Notify.clearBudget(getApplication(), server, paneId)
    startBudgetChecks()
    return true
}

internal fun AppViewModel.removeTaskBudget(paneId: String) {
    current?.id?.let { TaskBudgets.leave(getApplication(), it, paneId) }
}

/** Looks at the limits while the app is in front or watching behind ([AppViewModel.canPoll]). */
internal fun AppViewModel.startBudgetChecks() {
    if (budgetJob?.isActive == true) return
    budgetJob = viewModelScope.launch {
        while (isActive) {
            delay(CHECK_EVERY_MS)
            checkTaskBudgets()
        }
    }
}

/** One look at every limit of the open server. */
internal fun AppViewModel.checkTaskBudgets() {
    if (!canPoll || locked) return
    val server = current?.id ?: return
    TaskBudgets.all(prefs).forEach { (key, budget) ->
        if (!key.startsWith("$server|")) return@forEach
        val paneId = key.removePrefix("$server|")
        val pane = pane(paneId) ?: return@forEach
        if (!budget.holds(pane)) {
            // No agent at all may be one bad read; another one in its place ends the limit.
            if (pane.agent != null) TaskBudgets.leave(getApplication(), server, paneId)
            return@forEach
        }
        val reading = budgetWindows(pane).firstOrNull { it.window == budget.window }
        val next = budget.read(reading)
        if (next != budget) TaskBudgets.put(prefs, key, next)
        if (pane.status == Status.WORKING && budget.due(reading)) stopForBudget(server, paneId)
    }
}

/**
 * The one Stop of a limit: the Stop button's keys, after a fresh read shows the same agent still working, with the
 * figure looked at again. The limit is saved as spent before the keys go, so nothing sends them twice.
 */
private fun AppViewModel.stopForBudget(server: String, paneId: String) {
    val h = herdr ?: return
    val connection = h.connectionIdentity ?: return
    val key = TaskBudgets.key(server, paneId)
    if (!budgetSending.add(key)) return
    fun same() = !locked && herdr === h && current?.id == server && link == Link.CONNECTED && h.connectionIdentity === connection
    viewModelScope.launch {
        try {
            val fresh = try {
                h.relayPane(paneId, connection)
            } catch (c: CancellationException) {
                throw c
            } catch (e: LinkDown) {
                if (herdr === h) linkLostForPaneRead(e)
                return@launch
            } catch (_: Exception) {
                return@launch // Nothing was sent; the next look tries again.
            }
            val budget = TaskBudgets.all(prefs)[key] ?: return@launch
            if (!same() || fresh == null || fresh.status != Status.WORKING || !budget.holds(fresh) || hermesUnconfirmed(paneId)) return@launch
            val pane = pane(paneId) ?: return@launch
            val reading = budgetWindows(pane).firstOrNull { it.window == budget.window }
            if (!budget.due(reading)) return@launch
            val spent = budget.read(reading).copy(state = BudgetState.UNSURE)
            val permit = writeGate.open(server to paneId, WritePermit { same() }) ?: return@launch
            TaskBudgets.put(prefs, key, spent)
            val state = try {
                h.sendKeys(paneId, *stopKeys(fresh.agent).toTypedArray(), expectedConnection = connection, permit = permit)
                DiagLog.log("send", "$paneId: stop (quota limit)")
                BudgetState.STOPPED
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                if (e is LinkDown && herdr === h) linkLostForPaneRead(e)
                if (writeRefusedBeforeInput(e)) BudgetState.ARMED else BudgetState.UNSURE
            } finally {
                writeGate.finish(server to paneId, permit)
            }
            // A limit changed or removed while the keys went stays as the user left it.
            if (TaskBudgets.all(prefs)[key] != spent) return@launch
            val done = if (state == BudgetState.ARMED) budget else spent.copy(state = state)
            TaskBudgets.put(prefs, key, done)
            if (state != BudgetState.ARMED) Notify.budget(getApplication(), server, current?.label.orEmpty(), paneId,
                pane.agentName, budgetStoppedText(done))
        } finally {
            budgetSending.remove(key)
        }
    }
}

internal fun budgetStoppedText(b: TaskBudget): String =
    if (b.state == BudgetState.UNSURE) "It may have stopped at ${budgetPercent(b.last, b.estimated)}. Continue?"
    else "Stopped at ${budgetPercent(b.last, b.estimated)}. Continue?"
