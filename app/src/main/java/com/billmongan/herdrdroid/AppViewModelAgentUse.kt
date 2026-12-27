package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.ContextParts
import com.billmongan.herdrdroid.herdr.ContextPartsStore
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.herdr.readAgentUse
import com.billmongan.herdrdroid.herdr.readContextParts
import com.billmongan.herdrdroid.herdr.summarizeAgentUse
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The agent token totals are read from logs that can be large, so not with every round. */
internal const val AGENT_USE_EVERY_MS = 5 * 60_000L

/** While a first read is still counting, it is asked again soon, not in five minutes (F3). */
internal const val AGENT_USE_AGAIN_MS = 20_000L

/** The agents whose session logs the reader knows how to read. The rest are never asked (F2). */
internal val AGENT_USE_READABLE = setOf("claude", "codex", "pi", "omp")

/** 2.3.5: the token totals each server's agent session logs hold, per agent and folder. */
internal class AgentUseStore {
    val samples = com.billmongan.herdrdroid.quota.TokenSamples()
    var use by mutableStateOf<Map<String, Map<String, AgentUse>>>(emptyMap())
        private set
    private val tried = mutableMapOf<String, Long>()
    private val incomplete = mutableSetOf<String>()

    fun due(key: String, every: Long, now: Long): Boolean {
        val wait = if (key in incomplete) minOf(every, AGENT_USE_AGAIN_MS) else every
        if (now - (tried[key] ?: 0L) < wait) return false
        tried[key] = now
        return true
    }

    fun took(serverId: String, key: String, read: AgentUse) {
        samples.record(serverId, key.substringAfter('|'), read, System.currentTimeMillis())
        val retryKey = "$serverId|$key"
        if (read.complete) incomplete.remove(retryKey) else incomplete.add(retryKey)
        val map = use[serverId] ?: emptyMap()
        use = use + (serverId to (map + (key to read)))
    }
}

/** Reads the token totals of [serverId]'s agent logs, one folder at a time, and keeps whatever came back. */
internal suspend fun AppViewModel.readAgentUse(serverId: String, h: Herdr, panes: List<Pane>) {
    if (!showQuotas) return
    val now = System.currentTimeMillis()
    val seen = mutableSetOf<String>()
    for (pane in panes) {
        val agent = QuotaProfiles.key(pane.agent) ?: pane.agent.orEmpty()
        // OpenCode's own reader already reads its tokens; never read them twice.
        if (agent.isEmpty() || agent == "opencode") continue
        // Only the agents the reader knows are asked; the rest would answer with a false zero (F2).
        if (agent !in AGENT_USE_READABLE) continue
        val key = "$agent|${pane.cwd}"
        if (!seen.add(key)) continue
        if (!agentUse.due("$serverId|$key", AGENT_USE_EVERY_MS, now)) continue
        val read = try {
            h.readAgentUse(agentUseProgram, agent, pane.cwd, 2L)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: continue
        agentUse.took(serverId, key, read)
    }
}

/** What the reader last said for one pane's folder, or null when it has not answered. */
internal fun AppViewModel.agentUseOf(serverId: String, agent: String, cwd: String): AgentUse? =
    agentUse.use[serverId]?.get("${QuotaProfiles.key(agent) ?: agent}|$cwd")

/** The tokens and dollars the card and the Usage screen show for one pane. */
internal fun AppViewModel.agentUseSummary(serverId: String, agent: String, cwd: String): AgentUseSummary {
    val use = agentUseOf(serverId, agent, cwd)
    return summarizeAgentUse(agent, use, openCodeUsage.settings(serverId))
}

/** One folder's agent tokens, for the Usage screen's agent list. */
internal data class AgentUseEntry(val serverId: String, val agent: String, val cwd: String, val summary: AgentUseSummary)

/** Every folder the reader has answered, by agent. */
internal fun AppViewModel.agentUseEntries(): List<AgentUseEntry> =
    agentUse.use.flatMap { (serverId, map) ->
        map.map { (key, use) ->
            val agent = key.substringBefore("|")
            val cwd = key.substringAfter("|", "")
            AgentUseEntry(serverId, agent, cwd, summarizeAgentUse(agent, use, openCodeUsage.settings(serverId)))
        }
    }.filter { it.summary.read }
        .sortedBy { it.agent }

/** hd238 B: the tap-only breakdown, by server, agent and folder. Never polled; read on every tap. */
internal fun AppViewModel.contextPartsAt(serverId: String, agent: String, cwd: String): ContextParts? =
    contextParts.parts["$serverId|$agent|$cwd"]

internal fun AppViewModel.contextPartsFailed(serverId: String, agent: String, cwd: String): Boolean =
    contextParts.failed["$serverId|$agent|$cwd"] == true

/** Reads the breakdown for one pane on tap, again on every tap. While it runs an old answer may show. */
internal fun AppViewModel.openContextParts(serverId: String, agent: String, cwd: String, session: String? = null) {
    val key = "$serverId|$agent|$cwd"
    if (key in contextParts.loading) return
    val h = clientFor(serverId)
    if (h == null) {
        // No connection: say so at once, never leave the sheet on "Reading the log…".
        contextParts.failed = contextParts.failed + (key to true)
        return
    }
    contextParts.loading = contextParts.loading + key
    contextParts.failed = contextParts.failed - key
    viewModelScope.launch {
        try {
            val program = if (agent == "opencode") openCodeUseProgram else agentUseProgram
            val read = h.readContextParts(program, agent, cwd, session = session)
            if (read == null) contextParts.failed = contextParts.failed + (key to true)
            else contextParts.parts = contextParts.parts + (key to read)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            contextParts.failed = contextParts.failed + (key to true)
        } finally {
            contextParts.loading = contextParts.loading - key
        }
    }
}
