package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.ConnectionChanged
import kotlinx.coroutines.CancellationException

/**
 * A confirmed voice message to a pane on the open server. It goes only to the occupant that was
 * read back to the user: the same pane, tab, agent, folder, terminal and agent session, checked
 * against a fresh snapshot immediately before dispatch (2.0.1 finding 1). The write holds the
 * pane's dispatch lane and a revocable permit (findings 2 and 4).
 */
internal class LocalPromptSend(private val dispatch: PaneDispatch, private val gate: WriteGate) {
    interface Port {
        /** A fresh read of the pane, or null when it can't be read. */
        suspend fun pane(id: String): Pane?
        /** The pane's visible screen, or null when it can't be read. */
        suspend fun viewport(id: String): String?
        /** 2.3.0: [viewport] as [blocked] judges it ([Herdr.withoutProvenSuggestion]). */
        suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean): String = viewport
        /** A draft, question, queued message or other reason not to type into [fresh]. */
        fun blocked(fresh: Pane, viewport: String): Boolean
        /** One agent prompt that the transport starts only while [permit] is open. */
        suspend fun send(fresh: Pane, text: String, permit: WritePermit)
        /** 2.2.7: a message too long to type, put in the inbox as a checked file; throws when it can't. */
        suspend fun upload(name: String, bytes: ByteArray): UploadReceipt =
            throw UnsupportedOperationException("this server can't take a file")
    }

    enum class Outcome { SENT, REFUSED, NO_IDENTITY, CONNECTION_CHANGED, UNCERTAIN }

    /** 2.2.33: which check held a [Outcome.REFUSED] write, so its caller can say it and wait for it. Nothing was typed. */
    enum class Stop {
        /** Another write to the pane is still going in. */ LANE,
        /** The pane is being closed. */ CLOSING,
        /** The caller's own condition no longer holds. */ NOT_ALLOWED,
        /** The pane couldn't be read. */ NO_PANE,
        /** Another agent or session is in the pane. */ OTHER_SESSION,
        WORKING, QUESTION, SCROLLED, NO_SCREEN,
        /** [Port.blocked] said so. */ BLOCKED,
        /** Claude's box is in its "!" mode. */ SHELL,
        FAILED,
    }

    class Result(val outcome: Outcome, val failure: Exception? = null, val stop: Stop? = null)

    suspend fun send(server: String, expected: Occupant, text: String, allowed: () -> Boolean, port: Port, allowWorking: Boolean = false,
                     byScreen: Boolean = false, authorizedWrite: WritePermit = WritePermit()): Result {
        fun refused(stop: Stop) = Result(Outcome.REFUSED, stop = stop)
        val key = server to expected.pane
        if (!expected.stable) return Result(Outcome.NO_IDENTITY)
        fun valid() = allowed() && !gate.isClosing(key)
        // 2.2.33: a menu action reads the end of the pane's text, which a scrolled view does not move.
        fun atEnd(p: Pane) = byScreen || (p.scrollOffset ?: 0) == 0
        fun ready(p: Pane?) = p != null && Occupant.of(p) == expected &&
            (p.status == Status.IDLE || p.status == Status.DONE || allowWorking && p.status == Status.WORKING) && atEnd(p)
        // 2.2.20, a menu action ([byScreen]): herdr calls Claude Code working while only its background agents run; the
        // screen read below decides.
        fun screenDecides(p: Pane?) = byScreen && p != null && Occupant.of(p) == expected && p.status == Status.WORKING &&
            takesInputDuringBackgroundWork(p.agent)
        fun stop(p: Pane?): Stop = when {
            !valid() -> if (gate.isClosing(key)) Stop.CLOSING else Stop.NOT_ALLOWED
            p == null -> Stop.NO_PANE
            Occupant.of(p) != expected -> Stop.OTHER_SESSION
            p.status == Status.NEEDS_YOU -> Stop.QUESTION
            !atEnd(p) -> Stop.SCROLLED
            else -> Stop.WORKING
        }
        val release = dispatch.tryAcquire(key) ?: return refused(Stop.LANE)
        val permit = gate.open(key, authorizedWrite) ?: run { release(); return refused(Stop.CLOSING) }
        try {
            if (!valid()) return refused(stop(null))
            // 2.2.7: too long to type: a checked file in the inbox first, then every check below on a
            // fresh read, and one line pointing at it (pre-review L2: checked after the upload, not before).
            val outgoing = when (LongText.plan(text)) {
                is LongText.Plan.Single -> text
                is LongText.Plan.Attachment -> port.upload("agent-message.txt", text.toByteArray(Charsets.UTF_8)).let { r ->
                    SentFiles.remember(r.path, text); LongText.fileLine(r)
                }
            }
            if (!valid()) return refused(stop(null))
            val fresh = port.pane(expected.pane)
            if (!valid() || fresh == null || !ready(fresh) && !screenDecides(fresh)) return refused(stop(fresh))
            val read = port.viewport(expected.pane)
            if (!valid()) return refused(stop(null))
            if (read.isNullOrBlank()) return refused(Stop.NO_SCREEN)
            val visible = port.settled(fresh, read, ::valid)
            if (!valid()) return refused(stop(null))
            if (port.blocked(fresh, visible)) return refused(Stop.BLOCKED)
            // Behind a "!", empty or not, the agent's shell would run the text.
            if (shellModeText(visible, fresh.agent) != null) return refused(Stop.SHELL)
            if (!ready(fresh) && inputStatus(fresh, visible) != Status.IDLE) return refused(Stop.WORKING)
            // The occupant may have been replaced while the screen was read.
            // A screen read while idle cannot clear a later transition to working.
            val last = port.pane(expected.pane)
            if (!valid() || last == null) return refused(stop(last))
            if (!ready(last) && !(screenDecides(fresh) && screenDecides(last) && inputStatus(last, visible) == Status.IDLE))
                return refused(stop(last))
            port.send(if (ready(last)) last else last.copy(status = Status.IDLE), outgoing, permit)
            return Result(Outcome.SENT)
        } catch (c: CancellationException) {
            if (permit.submitted) return Result(Outcome.UNCERTAIN)
            throw c
        } catch (_: WriteRevoked) {
            return refused(Stop.CLOSING)
        } catch (e: CardChanged) {
            return Result(Outcome.REFUSED, e, Stop.NO_SCREEN)
        } catch (e: ConnectionChanged) {
            return Result(if (permit.submitted) Outcome.UNCERTAIN else Outcome.CONNECTION_CHANGED, e)
        } catch (e: Exception) {
            return Result(if (permit.submitted) Outcome.UNCERTAIN else Outcome.REFUSED, e, Stop.FAILED)
        } finally {
            gate.finish(key, permit)
            release()
        }
    }
}
