package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.readAgentUse
import kotlinx.coroutines.CancellationException

/** The agent token totals are read from logs that can be large, so not with every round. */
internal const val AGENT_USE_EVERY_MS = 5 * 60_000L

/** 2.3.5: the token totals each server's agent session logs hold, per agent and folder. */
internal class AgentUseStore {
    var use by mutableStateOf<Map<String, Map<String, AgentUse>>>(emptyMap())
        private set
    private val tried = mutableMapOf<String, Long>()

    fun due(key: String, every: Long, now: Long): Boolean {
        if (now - (tried[key] ?: 0L) < every) return false
        tried[key] = now
        return true
    }

    fun took(serverId: String, key: String, read: AgentUse) {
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
        val agent = pane.agent.orEmpty()
        // OpenCode's own reader already reads its tokens; never read them twice.
        if (agent.isEmpty() || agent == "opencode") continue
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
