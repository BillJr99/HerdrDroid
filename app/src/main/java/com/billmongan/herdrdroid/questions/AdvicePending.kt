package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.transcript.UserItem

/**
 * hd237-advice-in-place: whether a recommendation for exactly this question is still on its way.
 *
 * The card must stay put while it is out, so the feed, the chat and the count ask here before they let a
 * pane that started working (or whose screen changed under the request) take the old question away.
 * A request counts when the phone filed it ([question-advice] holds its id and digest), when the typed
 * notice names the same id and digest, or when the running plugin names this pane's question among its
 * routes. A suggestion that already came back ends it.
 */
internal fun AppViewModel.adviceRequestOut(serverId: String, paneId: String, prompt: Prompt?): Boolean {
    if (locked || !coordinatorAdviceEnabled(serverId)) return false
    val pane = paneOn(serverId, paneId) ?: return false
    val shown = prompt ?: cardCache.get(serverId, paneId, pane)?.prompt ?: cardCache.peek(serverId, paneId)?.prompt
        ?: return false
    if (questionAdvice(serverId, paneId, shown) != null) return false
    val asked = adviceForPrompt(serverId, pane, shown).singleOrNull() ?: return false
    val prefs = getApplication<Application>().getSharedPreferences("question-advice", Context.MODE_PRIVATE)
    val keys = prefs.getStringSet(serverId, null).orEmpty()
    if ("${asked.id}:${asked.digest}" in keys) return true
    // The id the phone filed may carry the open question's log key, which a cold recompute cannot reproduce.
    // The typed notice names the same id and digest, so read it there too (item 5: this text is the app's own).
    if (cardItems(serverId, paneId).orEmpty().filterIsInstance<UserItem>().any { item ->
            (item.text.startsWith("[FROM:herdrdroid]") || item.text.startsWith(ADVICE_FROM)) && keys.any { key ->
                val id = key.substringBefore(':'); val digest = key.substringAfter(':')
                "\"id\":\"$id\"" in item.text && "\"digest\":\"$digest\"" in item.text
            }
        }) return true
    val lead = adviceLead(serverId)?.coordinatorTab.orEmpty()
    return lead.isNotEmpty() && pluginChecks.recommendations.asked(serverId, asked.sourceKey, lead)
}
