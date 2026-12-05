package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.LinkDown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 2.2.15 (Bill, 2026-12-04: "Clicking background says not sent the pane changed ... that is a made up blocker"):
 * who one key (Background's Ctrl+B, Claude's Ctrl+Enter) is for. The same agent in the same terminal of the same
 * pane. What moves while that same agent works is not a new occupant: the folder herdr reports (its
 * `foreground_cwd` follows a foreground job into the job's own directory), the agent session (a /clear, a compact,
 * a resume) and the tab or workspace a moved pane sits in. Before, any of those, and any failed read, refused the
 * key as "the pane changed". The key itself is still checked against the live screen on the computer.
 * A different agent, or a new terminal, is still a change. An agent restarted in the same terminal is the same
 * occupant here; the computer's screen check (the running task, the input box, no dialog) still gates the key.
 */
internal fun sameKeyOccupant(was: Pane, now: Pane): Boolean =
    was.id == now.id && !was.agent.isNullOrBlank() && ruleAgent(was.agent) == ruleAgent(now.agent) &&
        (was.terminalId == null || now.terminalId == null || was.terminalId == now.terminalId)

/** The pane a key is bound to, with its occupant digest for the computer's own check, or why not. */
internal sealed interface KeyBind {
    data class Bound(val pane: Pane, val digest: String) : KeyBind
    data class Refused(val why: String) : KeyBind
}

internal const val KEY_OTHER_AGENT = "Not sent: another agent is in this pane now. No key went to it."
internal const val KEY_UNREAD = "Not sent: the pane couldn't be read just now. Try again."
internal const val KEY_SCROLLED = "Not sent: the pane is scrolled back at the computer. Scroll it to the bottom and try again."

/**
 * Reads [paneId]'s occupant fresh for a key meant for [expected]'s agent, up to [attempts] times: a read that fails
 * or a pane still scrolled back is read again after [pauseMs] instead of refusing at once. Only another agent or
 * terminal in the pane refuses at the first read.
 */
internal suspend fun Herdr.bindKey(paneId: String, connection: Any, expected: Pane, attempts: Int = 3, pauseMs: Long = 300): KeyBind {
    var why = KEY_UNREAD
    for (i in 0 until attempts) {
        if (i > 0) delay(pauseMs)
        val now = try {
            boundOccupant(paneId, connection)
        } catch (c: CancellationException) {
            throw c
        } catch (e: LinkDown) {
            throw e
        } catch (_: Exception) {
            null
        }
        when {
            now == null -> why = KEY_UNREAD
            !sameKeyOccupant(expected, now.first) -> return KeyBind.Refused(KEY_OTHER_AGENT)
            now.first.scrollOffset != 0 -> why = KEY_SCROLLED
            else -> return KeyBind.Bound(now.first, now.second)
        }
    }
    return KeyBind.Refused(why)
}

/**
 * Runs [send] with [bound]'s digest. When the computer's own check refuses it as another occupant
 * ([OccupantChanged]: nothing was typed), the pane is read again and, while the same agent is still there
 * ([sameKeyOccupant]), the key is tried again with the fresh digest, up to [retries] times. A different agent
 * or terminal ends it with the original [OccupantChanged].
 */
internal suspend inline fun <T> Herdr.withKeyRebind(paneId: String, connection: Any, bound: KeyBind.Bound, retries: Int = 2,
                                                   send: (digest: String) -> T): T {
    var digest = bound.digest
    var left = retries
    while (true) {
        try {
            return send(digest)
        } catch (e: OccupantChanged) {
            if (left-- <= 0) throw e
            digest = (bindKey(paneId, connection, bound.pane, attempts = 1) as? KeyBind.Bound)?.digest ?: throw e
        }
    }
}

/** What a Backgrounder run says when its key could not be bound: another agent, or a read that kept failing. */
internal fun keyBindOutcome(b: KeyBind?): Backgrounder.Outcome =
    if ((b as? KeyBind.Refused)?.why == KEY_OTHER_AGENT) Backgrounder.Outcome.TARGET_CHANGED else Backgrounder.Outcome.UNREADABLE
