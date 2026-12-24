package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.LinkDown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 2.2.15 (the user, 2026-12-04: "Clicking background says not sent the pane changed ... that is a made up blocker"):
 * who one key (Background's Ctrl+B, Claude's Ctrl+Enter) is for. One rule with the refusal policy's A-guard (2)
 * ([sameHarness]): the same pane with the same agent program. What moves while that same agent works is not a new
 * occupant: the folder herdr reports (its `foreground_cwd` follows a foreground job into the job's own directory),
 * the agent session (a /clear, a compact, a resume), the tab or workspace a moved pane sits in, and a restarted
 * terminal. The key itself is still checked against the live screen on the computer (the running task, the input
 * box, no dialog). Only a different agent is another occupant, and [bindKey] refuses that only when two reads
 * show it. A pane with no agent (a plain shell) is never a key's occupant.
 */
internal fun sameKeyOccupant(was: Pane, now: Pane): Boolean = !was.agent.isNullOrBlank() && sameHarness(was, now)

/** The pane a key is bound to, with its occupant digest for the computer's own check, or why not. */
internal sealed interface KeyBind {
    data class Bound(val pane: Pane, val digest: String) : KeyBind
    /** [why] is the message; [readings] what each read saw (two for another agent), for the dialog; [others] those panes. */
    data class Refused(val why: String, val readings: List<String> = emptyList(), val others: List<Pane> = emptyList()) : KeyBind
}

internal const val KEY_OTHER_AGENT = "Not sent: another agent is in this pane now. No key went to it."
internal const val KEY_UNREAD = "Not sent: the pane couldn't be read just now. Try again."
internal const val KEY_SCROLLED = "Not sent: the pane is scrolled back at the computer. Scroll it to the bottom and try again."

/**
 * Reads [paneId]'s occupant fresh for a key meant for [expected]'s agent, up to [attempts] times, [pauseMs] apart:
 * a read that fails or a pane still scrolled back is read again instead of refusing at once, and another agent
 * refuses only when two reads show it (the refusal policy's A-guard (2), the same rule as [harnessChanged]); one
 * read of the same agent binds. When every read failed, [listed] (a fresh read of the computer's pane list) tells a
 * pane that is gone ([PANE_NOT_LISTED]) from one that could not be read.
 */
internal suspend fun Herdr.bindKey(paneId: String, connection: Any, expected: Pane, attempts: Int = 3, pauseMs: Long = 300,
                                   listed: (suspend () -> Boolean?)? = null): KeyBind {
    var why = KEY_UNREAD
    val others = mutableListOf<Pane>()
    var read = false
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
        if (now != null) read = true
        when {
            now == null -> why = KEY_UNREAD
            !sameKeyOccupant(expected, now.first) -> {
                others += now.first
                // Final review round 2 (codex R1-5): two reads that disagree (codex, then grok) are no proof; the next
                // read decides. Only two reads that agree on one other harness ([confirmedOther]) refuse as another agent.
                if (confirmedOther(others) || attempts == 1)
                    return KeyBind.Refused(KEY_OTHER_AGENT, otherReadings(expected, others), others.toList())
                why = KEY_UNREAD
            }
            now.first.scrollOffset != 0 -> why = KEY_SCROLLED
            else -> return KeyBind.Bound(now.first, now.second)
        }
    }
    // Review of 2.2.15 (to-do d): a pane gone from the computer's list is said as such, not as an unreadable pane.
    if (!read && listed != null) {
        val present = runCatching { listed() }.getOrElse {
            if (it is CancellationException || it is LinkDown) throw it
            null
        }
        if (present == false) return KeyBind.Refused(PANE_NOT_LISTED)
    }
    // Reads of other harnesses that never agreed: unread, with what each read saw for the dialog.
    if (why == KEY_UNREAD && others.isNotEmpty()) return KeyBind.Refused(KEY_UNREAD, otherReadings(expected, others), others.toList())
    return KeyBind.Refused(why)
}

/** Whether [others] (reads of another harness) hold two reads that agree on one harness. */
internal fun confirmedOther(others: List<Pane>): Boolean =
    others.groupingBy { ruleAgent(it.agent) }.eachCount().values.any { it >= 2 }

private fun otherReadings(expected: Pane, others: List<Pane>) =
    listOf("For: ${occupantReading(expected)}") + others.map { "In the pane now: ${occupantReading(it)}" }

/**
 * Runs [send] with [bound]'s digest. When the computer's own check refuses it as another occupant
 * ([OccupantChanged]: nothing was typed), the pane is read again ([bindKey], up to three reads) and, while the same
 * agent is still there ([sameKeyOccupant]), the key is tried again with the fresh digest, up to [retries] times.
 *
 * Final review round 2: when the retries run out and every rebind found the same harness, the refusal is the unread one
 * ([KeyRebindRefused], Try again), never [OccupantChanged].
 *
 * Final review of 2.2.15 (codex finding 5): a digest mismatch also happens when the same harness restarts, so a
 * replacement is claimed (the original [OccupantChanged]) only when two reads agree on one different harness. Any
 * other fresh refusal (unread, scrolled back, gone, or two reads that disagree) keeps its own reason
 * ([KeyRebindRefused]), never "replaced".
 */
internal suspend inline fun <T> Herdr.withKeyRebind(paneId: String, connection: Any, bound: KeyBind.Bound, retries: Int = 2,
                                                   pauseMs: Long = 300, send: (digest: String) -> T): T {
    var digest = bound.digest
    var left = retries
    while (true) {
        try {
            return send(digest)
        } catch (e: OccupantChanged) {
            // The pane is read again first, also after the last retry (final review round 2, codex R1-5): when every
            // rebind found the same harness and the computer still refused, that is no replacement but a pane whose
            // check could not be passed just now: the unread refusal, with Try again.
            digest = when (val b = bindKey(paneId, connection, bound.pane, pauseMs = pauseMs)) {
                is KeyBind.Bound -> if (left-- <= 0) throw KeyRebindRefused(KeyBind.Refused(KEY_UNREAD,
                    listOf("For: ${occupantReading(bound.pane)}", "In the pane now: ${occupantReading(b.pane)}"))) else b.digest
                is KeyBind.Refused -> throw rebindRefusal(b) ?: e
            }
        }
    }
}

/** A rebind after the computer's refusal that failed for a reason of its own ([withKeyRebind]): nothing was typed. */
internal class KeyRebindRefused(val refused: KeyBind.Refused) : Exception(refused.why)

/** Null when [b] is a confirmed replacement (two reads agree on one other harness), else the refusal to keep. */
internal fun rebindRefusal(b: KeyBind.Refused): KeyRebindRefused? {
    if (b.why == KEY_OTHER_AGENT && confirmedOther(b.others)) return null
    return KeyRebindRefused(if (b.why == KEY_OTHER_AGENT) KeyBind.Refused(KEY_UNREAD, b.readings) else b)
}

/** What a Backgrounder run says when its key could not be bound: another agent, a scrolled or gone pane, or a read that kept failing. */
internal fun keyBindOutcome(b: KeyBind?): Backgrounder.Outcome = when ((b as? KeyBind.Refused)?.why) {
    KEY_OTHER_AGENT -> Backgrounder.Outcome.TARGET_CHANGED
    KEY_SCROLLED -> Backgrounder.Outcome.SCROLLED
    PANE_NOT_LISTED -> Backgrounder.Outcome.NOT_LISTED
    else -> Backgrounder.Outcome.UNREADABLE
}

/**
 * 2.2.15 refusal policy for a key that could not be bound ([bindKey]): the message, and the dialog with what was
 * read. Another agent (seen on two reads) or a scrolled-back pane: Show terminal only, since a key to another agent
 * or to a scrolled screen is never sent blind. A pane that could not be read: Try again, which runs the whole
 * checked action again ([retry]; never a bare key). A pane that is gone: the message only.
 */
internal fun offerKeyRefusal(paneId: String, agentName: String, r: KeyBind.Refused, valid: () -> Boolean, retry: (() -> Unit)?) {
    if (r.why == PANE_NOT_LISTED) return
    val title = when (r.why) {
        KEY_OTHER_AGENT -> "Not sent to ${agentName.ifBlank { "this pane" }}: another agent is in the pane"
        KEY_SCROLLED -> "Not sent: ${agentName.ifBlank { "the pane" }} is scrolled back at the computer"
        else -> "Not sent: ${agentName.ifBlank { "the pane" }} couldn't be read"
    }
    SendAnyway.offer(SendAnywayAsk(paneId, title, r.readings.ifEmpty { listOf(r.why) }, confirmLabel = "Try again",
        onConfirm = retry?.takeIf { r.why == KEY_UNREAD }, valid = valid))
}
