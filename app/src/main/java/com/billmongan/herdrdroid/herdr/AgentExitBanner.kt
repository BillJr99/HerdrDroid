package com.billmongan.herdrdroid.herdr

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 2.2.17: an agent that was in a pane and is gone, so the chat can offer one-tap Restart. */
data class AgentExit(val agent: String, val agentName: String, val sessionId: String?)

/**
 * 2.2.17: whether a pane whose agent quit is known to be at its shell, so its chat shows the exited banner.
 * Only when herdr now reports no agent (or a plain "shell") for a pane that had one, the pane is idle or done,
 * it is the same terminal, and [screen] ends at a shell prompt. A working or waiting pane, a screen that is not a
 * shell prompt, and a pane that never had an agent all say no.
 */
fun detectAgentExit(
    previous: Pane, agentNow: String?, status: Status, terminalId: String?, screen: String?,
): AgentExit? {
    if (previous.agent.isNullOrBlank()) return null
    if (!agentNow.isNullOrBlank() && !agentNow.equals("shell", ignoreCase = true)) return null
    if (status == Status.WORKING || status == Status.NEEDS_YOU) return null
    if (previous.terminalId != null && terminalId != null && previous.terminalId != terminalId) return null
    if (screen.isNullOrBlank() || !AgentUpdates.atShellPrompt(screen)) return null
    return AgentExit(previous.agent, previous.agentName, previous.sessionId)
}

/** A resume launch the shell can run: herdr starts [kind] where it knows it, otherwise [executable] runs. */
internal data class ResumeLaunch(val kind: String?, val executable: String, val args: List<String>)

/**
 * 2.2.17: each agent's own documented launch that resumes its most recent session (or [sessionId] where it takes
 * one), checked in the installed program's help. Null for an agent the app has no resume launch for: the banner
 * still says it is not running, but offers no Restart.
 */
internal fun resumeLaunch(agent: String?, sessionId: String?): ResumeLaunch? {
    val id = sessionId?.takeIf { AgentUpdates.SESSION_ID.matches(it) }
    return when (ruleAgent(agent)) {
        "claude" -> ResumeLaunch("claude", "claude", id?.let { listOf("--resume", it) } ?: listOf("--continue"))
        "codex" -> ResumeLaunch("codex", "codex", id?.let { listOf("resume", it) } ?: listOf("resume", "--last"))
        "grok" -> ResumeLaunch("grok", "grok", listOf("--continue"))
        "vibe" -> ResumeLaunch(null, "vibe", listOf("--continue"))
        // GitHub Copilot CLI 1.0.125: -r/--resume [<session id>]; the id is its session-state folder.
        "copilot" -> ResumeLaunch("copilot", "copilot", id?.let { listOf("--resume", it) } ?: listOf("--resume"))
        // Junie: --resume continues the last session; --session-id picks one.
        "junie" -> ResumeLaunch(null, "junie", id?.let { listOf("--resume", "--session-id=$it") } ?: listOf("--resume"))
        "opencode" -> ResumeLaunch("opencode", "opencode", id?.let { listOf("--session", it) } ?: listOf("--continue"))
        "pi" -> ResumeLaunch("pi", "pi", listOf("--resume"))
        "omp" -> ResumeLaunch("omp", "omp", id?.let { listOf("--resume=$it") } ?: listOf("--resume"))
        "agy" -> ResumeLaunch("agy", "agy", id?.let { listOf("--conversation", it) } ?: listOf("--continue"))
        "muse" -> ResumeLaunch("muse", "muse", id?.let { listOf("resume", it) } ?: listOf("resume", "--last"))
        else -> null
    }
}

/**
 * 2.2.17: per-pane memory of an agent that quit, its banner note, and the one tap that sends the agent's own
 * resume launch. The view model supplies the connection and dispatch guards; this class owns the state.
 */
internal class AgentExitBanner(
    private val scope: CoroutineScope,
    private val foreground: () -> Boolean,
    private val acquire: (Pair<String, String>) -> (() -> Unit)?,
    private val closing: (Pair<String, String>) -> Boolean,
    private val send: suspend (Pane, AgentExit, String?, String?, String, List<String>, Any, () -> Boolean) -> Herdr.UpdateRestart,
    private val read: suspend (String) -> Unit,
) {
    private val lastAgentPanes = mutableMapOf<String, Pane>()
    private val exitedAgentPanes = mutableMapOf<String, Pane>()
    private val notes = mutableStateMapOf<String, String>()

    /**
     * Drops every pane that is not in [keys] (one raw list read's keys, for one server), so closed
     * panes do not linger in [lastAgentPanes], [exitedAgentPanes] and [notes] forever. L1.
     */
    fun prune(serverPrefix: String, keys: Set<String>, complete: Boolean) {
        // A partial poll (an omitted pane may still exist) must not wipe exit state.
        if (!complete) return
        val prefix = "$serverPrefix|"
        lastAgentPanes.keys.retainAll { !it.startsWith(prefix) || it in keys }
        exitedAgentPanes.keys.retainAll { !it.startsWith(prefix) || it in keys }
        notes.keys.retainAll { !it.startsWith(prefix) || it in keys }
    }

    /** One raw list read: remember a pane's agent, or mark the pane as one whose agent is gone. */
    /** Whether [key] still has a remembered last agent (for tests and prune checks). */
    fun hasLastAgent(key: String): Boolean = lastAgentPanes[key] != null

    fun remember(key: String, p: Pane) {
        if (p.agent != null) {
            lastAgentPanes[key] = p
            // A restart or a new agent in this pane ends its exited banner and any note.
            exitedAgentPanes.remove(key)
            notes.remove(key)
        } else if (lastAgentPanes[key] != null) {
            exitedAgentPanes[key] = lastAgentPanes[key]!!
        }
    }

    /** The agent that quit out of [key]'s pane, when [screen] is its shell prompt. */
    fun exit(key: String, status: Status, terminalId: String?, screen: String?): AgentExit? {
        val previous = exitedAgentPanes[key] ?: return null
        return detectAgentExit(previous, null, status, terminalId, screen)
    }

    fun note(key: String): String? = notes[key]

    /**
     * One tap on the banner: the agent's own resume launch, sent at its shell prompt under the pane's dispatch
     * guard. Nothing of the user's own words is ever typed.
     */
    fun restart(key: String, exit: AgentExit, pane: Pane, connection: Any, dispatchKey: Pair<String, String>) {
        val launch = resumeLaunch(exit.agent, exit.sessionId)
        if (launch == null) {
            notes[key] = "${exit.agentName} can't be restarted automatically yet. Open Terminal to start it."
            return
        }
        scope.launch {
            val release = acquire(dispatchKey) ?: run {
                notes[key] = "Another change is still being checked in this pane. Try again."
                return@launch
            }
            fun allowed() = foreground() && !closing(dispatchKey) && exitedAgentPanes[key] != null
            try {
                notes[key] = "Restarting ${exit.agentName}…"
                when (val r = send(pane, exit, pane.terminalId, launch.kind, launch.executable, launch.args, connection, ::allowed)) {
                    Herdr.UpdateRestart.Started -> notes[key] = "${exit.agentName} is starting on its session."
                    is Herdr.UpdateRestart.Failed -> notes[key] = "Couldn't restart ${exit.agentName}: ${r.message}"
                    Herdr.UpdateRestart.NotSent -> notes[key] = "Nothing was sent: the pane wasn't at its shell prompt."
                }
                read(pane.id)
            } catch (c: CancellationException) {
                throw c
            } catch (_: DeliveryUncertain) {
                // It may have gone: never typed again. The next reads watch for the agent coming back.
                notes[key] = "The restart may have gone through. Check the pane before restarting again."
            } catch (_: Exception) {
                notes[key] = "The restart could not be sent. Open Terminal to look, then try again."
            } finally {
                release()
            }
        }
    }
}
