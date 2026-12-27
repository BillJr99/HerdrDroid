package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cardCache
import com.billmongan.herdrdroid.coordinatorAdviceEnabled
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.paneOn
import com.billmongan.herdrdroid.plugins.pluginChecks

/**
 * hd237-advice-in-place: whether a recommendation for exactly this question is still on its way.
 *
 * The card must stay put while it is out, so the feed, the chat and the count ask here before they let a
 * pane that started working (or whose screen changed under the request) take the old question away.
 * A request counts when the phone filed it ([question-advice] holds its id and digest) or the running
 * plugin names this pane's question among its routes. A suggestion that already came back ends it.
 */
internal fun AppViewModel.adviceRequestOut(serverId: String, paneId: String, prompt: Prompt?): Boolean {
    if (locked || !coordinatorAdviceEnabled(serverId)) return false
    val pane = paneOn(serverId, paneId) ?: return false
    val shown = prompt ?: cardCache.get(serverId, paneId, pane)?.prompt ?: return false
    if (questionAdvice(serverId, paneId, shown) != null) return false
    val asked = adviceForPrompt(serverId, pane, shown).singleOrNull() ?: return false
    val prefs = getApplication<Application>().getSharedPreferences("question-advice", Context.MODE_PRIVATE)
    if (asked.key in prefs.getStringSet(serverId, null).orEmpty()) return true
    val lead = adviceLead(serverId)?.coordinatorTab.orEmpty()
    return lead.isNotEmpty() && pluginChecks.recommendations.asked(serverId, asked.sourceKey, lead)
}
