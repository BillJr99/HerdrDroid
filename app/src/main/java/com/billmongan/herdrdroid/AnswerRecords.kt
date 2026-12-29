package com.billmongan.herdrdroid

import android.content.Context
import com.billmongan.herdrdroid.herdr.AnswerLog
import com.billmongan.herdrdroid.herdr.AnsweredEntry
import com.billmongan.herdrdroid.herdr.Arrival
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.notify.Reminders
import com.billmongan.herdrdroid.store.AppPrefs

/*
 * 2.3.1: the one place where what came of an answer is written down. The answer paths call it once the outcome is known;
 * [AnswerLog] decides what may be kept.
 */

internal fun answerHistory(ctx: Context): List<AnsweredEntry> = AnswerLog.read(AppPrefs(ctx).answerLog, System.currentTimeMillis())

/** Answers end on different threads; each read, add and write of the saved history is one step. */
private val historyLock = Any()

internal fun clearAnswerHistory(ctx: Context) = synchronized(historyLock) { AppPrefs(ctx).answerLog = "" }

/** [prompt]: whatever else the question says, to tell a password or code prompt. */
internal fun AppViewModel.recordAnswer(
    serverId: String, agent: String, question: String, answer: String, arrival: Arrival, prompt: String = "",
    server: String = (servers.firstOrNull { it.id == serverId } ?: current?.takeIf { it.id == serverId })?.label.orEmpty(),
    at: Long = System.currentTimeMillis(),
) {
    val app = getApplication<android.app.Application>()
    val now = System.currentTimeMillis()
    val entry = AnswerLog.entry(agent, server, question, prompt, answer, at, arrival) ?: return
    val prefs = AppPrefs(app)
    synchronized(historyLock) { prefs.answerLog = AnswerLog.add(prefs.answerLog, entry, now) }
}

/** A card's answer on [paneId]. One that reached the agent also ends the pane's reminder. */
internal fun AppViewModel.recordCardAnswer(serverId: String, paneId: String, card: Prompt, answer: String, arrival: Arrival,
    agent: String = paneOn(serverId, paneId)?.agentName ?: "An agent") {
    if (arrival == Arrival.ARRIVED) Reminders.cancel(getApplication(), serverId, paneId)
    val command = card.parts?.command?.trim().orEmpty()
    recordAnswer(serverId, agent, listOf(card.question, command).filter { it.isNotBlank() }.distinct().joinToString("\n"), answer, arrival,
        prompt = (listOfNotNull(card.parts?.heading) + card.parts?.details.orEmpty()).joinToString("\n"))
}
