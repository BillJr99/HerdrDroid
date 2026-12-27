package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.LoggedToolUse
import com.billmongan.herdrdroid.herdr.RebuiltTallDialog
import com.billmongan.herdrdroid.herdr.completeTallDialogStyled
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The tool calls still waiting in a pane's subagent logs, and when they were read. */
internal class SubagentTools(val readAt: Long, val tools: List<LoggedToolUse>)

private const val SUBAGENT_LOGS = 4
private const val SUBAGENT_READ_MS = 1_500L
private const val SUBAGENT_AGAIN_MS = 5_000L

/**
 * 2.2.19 (the user: a long Bash permission was unreadable in Chat and Terminal): a permission taller than its pane that a
 * subagent asked for, completed from that subagent's own log; the session's log, which the chat reads, never holds
 * the call. The screen still proves the call ([com.billmongan.herdrdroid.herdr.claudeToolLogHistory]): the command's
 * visible rows must be its end. Read at most every [SUBAGENT_AGAIN_MS] and for at most [SUBAGENT_READ_MS].
 */
internal suspend fun AppViewModel.completeFromSubagentLog(
    serverId: String, paneId: String, screen: String, blocked: Boolean, version: String?,
): RebuiltTallDialog? {
    if (serverId != current?.id) return null
    val base = detectPrompt(sanitizeStyledLivePaneText(screen), blocked, "claude", version)
    if (base == null || !base.topOffScreen || base.claudeAsk || base.choices.isEmpty()) return null
    suspend fun complete(tools: List<LoggedToolUse>) =
        tools.firstNotNullOfOrNull { completeTallDialogStyled(screen, blocked, version, tool = it) { "" } }
    val key = "$serverId|$paneId"
    val kept = subagentTools[key]
    kept?.let { complete(it.tools) }?.let { return it }
    val now = System.nanoTime() / 1_000_000
    if (kept != null && now - kept.readAt < SUBAGENT_AGAIN_MS) return null
    val files = work[paneId]?.subagents.orEmpty().filter { it.active }.sortedByDescending { it.updated }.take(SUBAGENT_LOGS)
    val tools = mutableListOf<LoggedToolUse>()
    withTimeoutOrNull(SUBAGENT_READ_MS) {
        for (f in files) {
            readSubagent(paneId, JSONObject().put("pin", f.file).toString()).getOrNull()?.items.orEmpty()
                .filterIsInstance<ToolItem>().filter { it.state == ToolState.RUNNING }
                .mapNotNullTo(tools) { LoggedToolUse.fromToolItem(it.name, it.input, it.diff?.old, it.diff?.new, it.patch) }
        }
    }
    subagentTools[key] = SubagentTools(now, tools)
    return complete(tools)
}
