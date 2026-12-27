package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.ConnectionChanged
import com.billmongan.herdrdroid.ssh.LinkDown
import kotlinx.coroutines.CancellationException

/**
 * Agents whose input box the app may empty with Backspace (2.1.0). Backspace only deletes the
 * character before the cursor in each of these, so pressing it never submits, never quits and never
 * answers anything: Claude Code and Codex (their own line editors), Hermes (prompt_toolkit), and
 * Grok (the app already clears Grok's box this way before /privacy). Other agents show the draft
 * and Send draft, but no Clear draft, until their box is checked the same way.
 */
internal val DRAFT_CLEARABLE = setOf("claude", "codex", "hermes", "grok", "agy", "kiro", "vibe", "muse", "pi", "opencode", "freehand", "junie")

internal fun canClearDraft(agent: String?): Boolean = draftClearKey(agent) != null

/**
 * 2.2.8: the key Clear draft presses, per agent, or null where none is checked. Backspace for the
 * agents above, and for Agy 1.5.17, Kiro, Vibe 3.1.2, Muse Code 1.4.24, pi 1.6.0 and OpenCode 2.3.2,
 * each checked live in a throwaway pane (2026-11-25): "alpha beta gamma" typed, 16 Backspaces, the
 * box empty and nothing else changed. Ctrl+U for Oh My Pi 19.0.1 and Copilot 1.0.114, which delete
 * from the cursor to the start of the row: Ctrl+E (end of row) goes first in the same write, since
 * the screen shows no cursor there (checked live: with the cursor six left of the end, Ctrl+U alone
 * left " gamma", Ctrl+E then Ctrl+U emptied the box). One row only ([clearableDraft]).
 */
internal fun draftClearKey(agent: String?): String? = when (agent?.lowercase()) {
    in DRAFT_CLEARABLE -> "backspace"
    "omp", "copilot" -> "ctrl+u"
    else -> null
}

/** The keys one Ctrl+U clear presses: to the end of the row, then delete to its start. */
internal val LINE_CLEAR_KEYS = listOf("ctrl+e", "ctrl+u")

/** Whether Clear draft may run on [draft] in [agent]'s box: a Ctrl+U agent's draft must be one row. */
internal fun clearableDraft(agent: String?, draft: ComposerDraft): Boolean {
    val key = draftClearKey(agent) ?: return false
    return !draft.menu && !draft.partial && (key != "ctrl+u" || '\n' !in draft.text)
}

/**
 * 2.3.0: an automatic message the app typed itself, recognized by its whole text starting with one
 * "[FROM:" tag, then "]" and a space. It is on its way, not the user's draft, so for the first
 * [AUTOMATIC_NOTICE_MS] after the app first saw that exact text it is not reported at all; after that
 * it is, with [ComposerDraft.automaticNotice] set so the card says an automatic message is still in
 * the box. Any other text, or such a tag in the middle of a text, is an ordinary draft.
 */
private val AUTOMATIC_NOTICE = Regex("""^\[FROM:[^\]]+\] """)
internal const val AUTOMATIC_NOTICE_MS = 20_000L

/** A seen notice is forgotten this long after its window, so the map cannot grow without bound. */
private const val AUTOMATIC_NOTICE_PRUNE_MS = 10 * 60_000L
internal const val AUTOMATIC_NOTICE_STILL = "An automatic message is still in this box"

/** The clock behind the notice window, so a test can move it without sleeping. */
internal var automaticNoticeClock: () -> Long = { System.currentTimeMillis() }

/** When the app first saw each exact notice text, so its first [AUTOMATIC_NOTICE_MS] can be told. */
private val automaticNoticeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

/** True when the whole of [text] is an automatic message on its way (one tag, then "]" and a space). */
internal fun isAutomaticNotice(text: String?): Boolean = text != null && AUTOMATIC_NOTICE.containsMatchIn(text)

/**
 * True while [text], an automatic message, is inside its first [AUTOMATIC_NOTICE_MS] since the app
 * first saw it. A first sighting is recorded here, so the window starts at the first report.
 */
internal fun automaticNoticeWaiting(text: String?, now: Long = automaticNoticeClock()): Boolean {
    if (text == null || !isAutomaticNotice(text)) return false
    automaticNoticeAt.entries.removeIf { now - it.value >= AUTOMATIC_NOTICE_PRUNE_MS }
    val at = automaticNoticeAt[text] ?: now.also { automaticNoticeAt[text] = it }
    return now - at < AUTOMATIC_NOTICE_MS
}

/** The automatic message [screen] holds in [agent]'s box, if any, without judging its window. */
internal fun automaticNoticeIn(screen: String, agent: String?): String? =
    paneDraftRead(screen, agent)?.text?.takeIf(::isAutomaticNotice)

/** Test seam: forget every recorded sighting. */
internal fun automaticNoticeReset() = automaticNoticeAt.clear()

/**
 * 2.2.8: the draft in [agent]'s input box on [screen], for every agent the app reads: the glyph
 * composers ([composerDraftOf]), the boxes found by shape ([AgentComposers]: pi, Oh My Pi, Copilot)
 * and OpenCode's ([openCodeComposerDraft]). Null when the box is empty, shows only a placeholder, or
 * isn't found. 2.3.0: an automatic message on its way is left out for its first [AUTOMATIC_NOTICE_MS].
 */
internal fun paneDraftOf(screen: String, agent: String?): ComposerDraft? {
    val draft = paneDraftRead(screen, agent) ?: return null
    if (!isAutomaticNotice(draft.text)) return draft
    return if (automaticNoticeWaiting(draft.text)) null else draft.copy(automaticNotice = true)
}

private fun paneDraftRead(screen: String, agent: String?): ComposerDraft? = when {
    // The chat's draft card is display only: Oh My Pi's muted suggestion is left out of it (2.2.13). Every send, hold
    // and clear decision reads the box with [inputLineOf] or [paneBoxEmpty], which count that suggestion as typed.
    AgentComposers.handles(agent) -> AgentComposers.line(screen, agent, display = true)
        ?.takeIf { it.isNotBlank() && it != AgentComposers.UNSURE_BLANK }
        ?.let { ComposerDraft(it, bounded = true, menu = false) } ?: piPartDraft(screen, agent)
    isOpenCode(agent) -> openCodeComposerDraft(screen)?.let { ComposerDraft(it, bounded = true, menu = false) } ?: shellModeDraft(screen, agent)
    agent.equals("vibe", true) -> vibePaneDraftOf(screen)
    else -> composerDraftOf(screen, agent)?.let { d ->
        if (museLiteralLabel(screen, agent, d)) d.copy(literalLabel = true) else d
    } ?: shellModeDraft(screen, agent)
}

/**
 * 2.2.20: the stand-in an agent draws for pasted text it keeps out of sight. The real text is not on the screen, so the
 * app can show, save, retype or copy nothing but the label. Forms found in the installed agents (2026-12-18): Claude Code,
 * Agy, Oh My Pi and Freehand "[Pasted text #1 +12 lines]" ("+1 line", "#2", "#3 900 chars"); Claude Code also
 * "[...Truncated text #1 +40 lines...]" and "[✦ Team setup guide #2 +3 lines]"; Codex and Muse "[Pasted Content 1341 chars]"; pi
 * "[paste #1 +4 lines]", "[paste #1 1341 chars]", "[paste #2]"; OpenCode "[Pasted ~12 lines]"; Vibe "[Pasted 1341
 * characters]"; images "[Image #1]", Grok "[Image #1: path]" and OpenCode's "[Image 1]". Kiro, Junie and Grok text pastes are
 * not confirmed. An agent may break a row inside a label, at a space or inside a word or number, so every match is made
 * on the text with all whitespace removed, which is why [PASTE_LABEL_BODY] has none. The default for a stand-in not
 * listed: a bracket holding a word of 3 to 30 letters, an optional ":", "+", "~" or "(", and then "#N" or a count (commas
 * allowed) of chars, characters, lines or bytes holds the message, so a paste is not lost when this list ages. That also
 * holds typed words such as "[Issue #12]"; only the named forms are called "a label the agent shows" ([isPasteLabelOnly]).
 * "[todo]", "[v2]", "[PR #12]" and "[Image]" are not labels.
 */
internal fun hasPasteLabel(text: String?): Boolean = text != null && PASTE_LABEL_ANYWHERE.containsMatchIn(text.filterNot(Char::isWhitespace))

/** The forms listed above, by name: these are what the card calls "a label the agent shows". */
internal const val PASTE_LABEL_NAMED =
    """\[(?:Pasted(?:text#\d+(?:\+\d+lines?|\d+chars)?|Content\d+chars|~\d+lines?|\d+characters?)""" +
        """|paste#\d+(?:\+\d+lines?|\d+chars)?|Image#?\d+(?::[^\[\]]{1,200})?""" +
        """|\.\.\.Truncatedtext#\d+\+\d+lines?\.\.\.|\u2726?Teamsetupguide#\d+(?:\+\d+lines?)?)\]"""
/** The named forms plus the safe default: a word of 3 to 30 letters, an optional ":", "+", "~" or "(", then "#N" or a count. */
internal val PASTE_LABEL_BODY =
    PASTE_LABEL_NAMED.dropLast(3) + """|(?:\.\.\.)?[A-Za-z]{3,30}[:~+(]?(?:#\d+|\d[\d,]*(?:chars|characters|lines?|bytes))[^\[\]]{0,60})\]"""
private val PASTE_LABEL_ANYWHERE = Regex(PASTE_LABEL_BODY)
private val PASTE_LABEL_ONLY = Regex("^(?:$PASTE_LABEL_NAMED)+$")

/** True when [text] is nothing but named paste labels (each possibly wrapped over rows). */
internal fun isPasteLabelOnly(text: String?): Boolean = text != null && PASTE_LABEL_ONLY.matches(text.filterNot(Char::isWhitespace))

/** 2.2.8: [agent]'s input box positively found empty on [screen] (a placeholder counts as empty). */
internal fun paneBoxEmpty(screen: String?, agent: String?, display: Boolean = false): Boolean {
    if (screen.isNullOrBlank()) return false
    return when {
        AgentComposers.handles(agent) -> AgentComposers.line(screen, agent, display) == ""
        isOpenCode(agent) -> openCodeComposerEmpty(screen)
        else -> inputLineOf(screen, agent) == "" && composerDraftOf(screen, agent) == null
    }
}

/**
 * A draft typed in a pane's input box at the computer, as the chat shows it, and the two things
 * the app can do with it on an explicit tap (2.1.0): press Enter once to send it as it is, or press
 * Backspace to empty the box. Each re-reads the pane first and acts only on the same occupant, at
 * the bottom of its scrollback, with no question open and the very text that was shown. Each holds
 * the pane's dispatch lane and a revocable permit per write, like every other prompt write.
 */
internal class PaneDraftAction(private val dispatch: PaneDispatch, private val gate: WriteGate) {
    interface Port {
        /** A fresh read of the pane, or null when it can't be read. */
        suspend fun pane(id: String): Pane?
        /** The pane's live screen with its styles, or null when it can't be read. */
        suspend fun viewport(id: String): String?
        /** Type keys only while the permit is open and the host still sees the verified viewport. */
        suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean
        /** Time for the agent to redraw before the next read. */
        suspend fun pause(ms: Long)

        /** Notify the current connection owner without discarding the write outcome. */
        fun linkLost(error: LinkDown) {}
    }

    enum class Outcome {
        /** Enter went and a fresh read shows the input box empty. */
        SENT,
        /** A fresh read shows the input box empty. */
        CLEARED,
        /** The draft differs from the one shown: nothing was typed. */
        CHANGED,
        /** Not the same occupant, a question is open, scrolled back, another write, or the screen can't be read: nothing was typed. */
        REFUSED,
        /** Clear: Backspace went, but some text is still there. */
        PARTIAL,
        /** A key went, but the app could not see the result. Never retried. */
        UNCERTAIN,
        /** Send only: Enter could pick a highlighted command or suggestion, or the agent isn't idle. Nothing was typed. */
        NOT_SENDABLE,
    }

    companion object {
        /** Backspace rounds for Clear, each re-reading the box first. */
        const val MAX_CLEAR_ROUNDS = 6
        /** Backspaces in Clear's first round, a probe read back before any larger batch. */
        const val CLEAR_PROBE = 8
        /** Backspaces in one write. */
        const val MAX_KEYS_PER_ROUND = 2_000
        private const val SETTLE_MS = 600L
        private const val CONFIRM_READS = 4
        /** Reads Send on the card makes before it gives up on a pane that won't settle. */
        private const val SEND_READS = 6
    }

    /** A read after a key went: a failure is "can't see", never a reason to try again. */
    private suspend fun <T> readOrNull(read: suspend () -> T?): T? = try {
        read()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    // 2.2.15: the same agent in the same terminal ([sameKeyOccupant]); its folder or session moving is not a new occupant,
    // and the box's own words are checked before the key goes. A stale raw NEEDS_YOU ([isStaleBlockedStatus])
    // counts as IDLE on action as well as display.
    private fun effectiveStatus(pane: Pane, visible: String?): Status {
        if (isStaleBlockedStatus(pane.agent, pane.status, visible)) return Status.IDLE
        return pane.status
    }

    private fun ready(shown: Pane, fresh: Pane?, visible: String? = null): Boolean {
        if (fresh == null || !sameKeyOccupant(shown, fresh) || (fresh.scrollOffset ?: 0) != 0) return false
        val st = effectiveStatus(fresh, visible)
        return st != Status.NEEDS_YOU && st != Status.UNKNOWN
    }

    /** The draft on [visible], or null when nothing may be done with what it shows. */
    private fun draftOn(pane: Pane, visible: String?): ComposerDraft? {
        if (visible.isNullOrBlank()) return null
        if (dismissibleUsageFrame(pane.agent, visible) != null) return null
        if (detectPrompt(forPhone(visible), pane.status == Status.NEEDS_YOU, pane.agent) != null) return null
        return paneDraftOf(visible, pane.agent)
    }

    private fun emptyBox(pane: Pane, visible: String?, display: Boolean = false): Boolean = paneBoxEmpty(visible, pane.agent, display)

    /** 2.2.32: why the last [sendOnTap] stopped, per pane, as the one sentence the chat says. */
    val stopNote = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, String>()

    /** 2.2.32: panes whose last [sendOnTap] stopped only for something that passes by itself, with nothing typed. */
    val passing: MutableSet<Pair<String, String>> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 2.2.32: the Send draft or Clear draft still trying, per pane, so Cancel can end it. */
    val waits = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, kotlinx.coroutines.Job>()

    /** 2.2.15: what changed in the box, per pane, when the last action there said CHANGED (for its note). */
    val lastChange = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, String>()

    private fun changed(key: Pair<String, String>, shown: String, now: String?): Outcome {
        // The draft reads the same on a fresh look: only something else on screen moved (2.2.15).
        lastChange[key] = if (now != null && sameDraftText(shown, now)) DRAFT_UNCHANGED else draftChangeNote(shown, now)
        return Outcome.CHANGED
    }

    /** Presses Enter once, only if the box still holds [shownText]. [sent]: see [draftSendBlock]. */
    suspend fun send(server: String, shown: Pane, shownText: String, allowed: () -> Boolean, port: Port, sent: String? = null): Outcome =
        guarded(server, shown, shownText, allowed, port) { fresh, draft, visibleBefore ->
            if (draftSendBlock(draft, effectiveStatus(fresh, visibleBefore), fresh.agentName, sent) != null) return@guarded Outcome.NOT_SENDABLE
            // The permit re-checks [allowed] at the transport, right before the key goes.
            val permit = gate.open(server to shown.id, WritePermit(allowed)) ?: return@guarded Outcome.REFUSED
            try {
                if (!allowed()) return@guarded Outcome.REFUSED
                // Re-read inside the dispatch lane. The host also checks that exact viewport
                // in the same command immediately before Enter.
                val last = port.viewport(shown.id) ?: return@guarded Outcome.REFUSED
                val current = port.pane(shown.id)
                if (!allowed() || current == null || !ready(shown, current, last)) return@guarded Outcome.REFUSED
                val still = draftOn(current, last)
                    ?: return@guarded if (emptyBox(current, last)) changed(server to shown.id, shownText, null) else Outcome.REFUSED
                if (!still.bounded) return@guarded Outcome.REFUSED
                if (!sameDraftText(still.text, shownText)) return@guarded changed(server to shown.id, shownText, still.text)
                if (draftSendBlock(still, effectiveStatus(current, last), current.agentName, sent) != null) return@guarded Outcome.NOT_SENDABLE
                if (!port.checkedKeys(shown.id, listOf("enter"), last, permit))
                    return@guarded changed(server to shown.id, shownText, readOrNull { port.viewport(shown.id) }?.let { draftOn(current, it)?.text })
            } catch (e: WriteRevoked) {
                return@guarded Outcome.REFUSED
            } catch (c: CancellationException) {
                if (permit.submitted) return@guarded Outcome.UNCERTAIN
                throw c
            } catch (e: Exception) {
                if (e is LinkDown) port.linkLost(e)
                return@guarded if (permit.submitted) Outcome.UNCERTAIN else Outcome.REFUSED
            } finally {
                gate.finish(server to shown.id, permit)
            }
            // Sent only when the box is seen empty; never a second Enter.
            repeat(CONFIRM_READS) {
                port.pause(SETTLE_MS)
                val after = readOrNull { port.viewport(shown.id) }
                // A new suggestion after the send is not the sent draft: the confirmation reads as the chat shows the box.
                if (emptyBox(fresh, after, display = true)) return@guarded Outcome.SENT
            }
            Outcome.UNCERTAIN
        }

    /**
     * Send on the card (2.2.32): the tap does the checking and then sends. A read that is missing or still settling, or
     * a key the computer's own check turned down, is read again. A harness suggestion is accepted first and seen as
     * typed text before Enter; Enter goes once more only if the same text is still in the box. A stop that passes by
     * itself is also in [passing], and the card's caller tries it again. It stops for good only when
     * sending would be wrong (another agent, a question, an empty box, other text), and then [stopNote] holds the one
     * sentence that says so. [send] stays the single guarded Enter of the lost-Enter watch.
     */
    suspend fun sendOnTap(
        server: String, shown: Pane, shownText: String, allowed: () -> Boolean, port: Port,
        watchInBackground: Boolean = false,
    ): Outcome {
        val key = server to shown.id
        val name = shown.agentName
        fun stop(outcome: Outcome, why: String): Outcome {
            stopNote[key] = why
            return outcome
        }
        fun pass(why: String): Outcome {
            passing += key
            return stop(Outcome.REFUSED, why)
        }
        passing -= key
        val release = dispatch.tryAcquire(key) ?: return pass("another send to this pane is still running")
        try {
            stopNote.remove(key)
            var outcome = Outcome.REFUSED
            var why = "the pane didn't answer"
            var passes = true
            var accepted = false
            // True once a stopping reason was read twice: one odd frame of a redraw never stops a send, and a pane that
            // flickers still stops with that reason.
            val seen = HashSet<String>()
            fun twice(reason: String): Boolean = !seen.add(reason)
            repeat(SEND_READS) { read ->
                if (read > 0) port.pause(SETTLE_MS)
                if (!allowed() || gate.isClosing(key)) return pass("the app left this pane or lost the connection")
                val visible = readOrNull { port.viewport(shown.id) }
                val pane = readOrNull { port.pane(shown.id) }
                if (pane == null || visible.isNullOrBlank()) return@repeat
                // A reason is named only once confirmed: one seen a single time leaves the default when the reads run out.
                fun halt(to: Outcome, reason: String, soft: Boolean = false): Boolean {
                    if (!twice(reason)) return false
                    outcome = to
                    why = reason
                    passes = soft
                    return true
                }
                if (!sameKeyOccupant(shown, pane)) {
                    if (halt(Outcome.REFUSED, "Not sent: another agent is in this pane now, so open its chat instead.")) return stop(outcome, why)
                    return@repeat
                }
                if ((pane.scrollOffset ?: 0) != 0) {
                    halt(Outcome.REFUSED, "the pane is scrolled back at the computer", soft = true)
                    return@repeat
                }
                val live = answerable(visible, pane.agent, shownText)
                val status = effectiveStatus(pane, live)
                if (status == Status.NEEDS_YOU || hasRealDialogSignal(live, pane.agent) || dismissibleUsageFrame(pane.agent, visible) != null ||
                    detectPrompt(forPhone(live), false, pane.agent) != null
                ) {
                    if (halt(Outcome.REFUSED, "Not sent: $name is asking a question, so answer it first.")) return stop(outcome, why)
                    return@repeat
                }
                val draft = paneDraftOf(visible, pane.agent)
                if (draft == null) {
                    if (emptyBox(pane, visible) && halt(Outcome.CHANGED, "Not sent: $name's input box is empty now, so there is nothing to send.")) return stop(outcome, why)
                    return@repeat
                }
                if (!draft.bounded) {
                    halt(Outcome.NOT_SENDABLE, "Not sent: the box holds more than the screen shows, so send it at the computer.")
                    return@repeat
                }
                if (!sameShownDraft(shownText, draft.text)) {
                    // The box's words are not repeated here: they may be a pasted secret, and the card shows them anyway.
                    if (halt(Outcome.CHANGED, "Not sent: the box now holds other text than the card showed, so read it and tap Send again.")) return stop(outcome, why)
                    return@repeat
                }
                // IDLE on purpose: this asks only what Enter would pick. Whether the agent may be sent to is checked next.
                if (draftSendBlock(draft, Status.IDLE, name) != null) {
                    return stop(Outcome.NOT_SENDABLE, "Not sent: Enter would pick a command or list entry in $name, so finish it at the computer.")
                }
                if (status != Status.IDLE && status != Status.DONE) {
                    halt(Outcome.NOT_SENDABLE, "$name is busy", soft = true)
                    return@repeat
                }
                val suggestion = harnessSuggestionShown(visible, pane.agent)
                if (suggestion && accepted) return@repeat
                val went = keyOnTap(key, shown, if (suggestion) "tab" else "enter", visible, allowed, port)
                    ?: return if (!suggestion) Outcome.UNCERTAIN
                    else stop(Outcome.UNCERTAIN, "Tab may have gone to $name, so check its input box before trying again.")
                if (!went) {
                    outcome = Outcome.REFUSED
                    why = "the screen at the computer kept changing"
                    passes = true
                    return@repeat
                }
                if (suggestion) {
                    accepted = true
                    outcome = Outcome.REFUSED
                    why = "Not sent: $name did not take its own suggestion as text, so press Tab at the computer."
                    passes = false
                    return@repeat
                }
                // The chat checks the log before any further Enter. Other callers verify the box here.
                return if (watchInBackground) Outcome.SENT else confirmSent(key, shown, shownText, allowed, port)
            }
            return if (passes) pass(why) else stop(outcome, why)
        } finally {
            release()
        }
    }

    /**
     * The part of the screen where a key could answer a dialog. A Claude question held behind the very draft the card
     * showed is drawn over the input box and opens only once the draft goes, so only what follows its cue counts.
     */
    private fun answerable(screen: String, agent: String?, shownText: String): String {
        if (!agent.equals("claude", true) || !claudeQuestionBehindDraft(screen)) return screen
        if (paneDraftOf(screen, agent)?.let { sameShownDraft(shownText, it.text) } != true) return screen
        val rows = screen.lines()
        return rows.drop(rows.indexOfLast { claudeQuestionBehindDraft(it) } + 1).joinToString("\n")
    }

    /** One checked key: true went, false nothing typed, null when it may have gone and can't be told. */
    private suspend fun keyOnTap(
        key: Pair<String, String>, shown: Pane, name: String, visible: String, allowed: () -> Boolean, port: Port,
    ): Boolean? {
        val permit = gate.open(key, WritePermit(allowed)) ?: return false
        return try {
            port.checkedKeys(shown.id, listOf(name), visible, permit)
        } catch (c: CancellationException) {
            if (permit.submitted) null else throw c
        } catch (e: Exception) {
            if (e is LinkDown) port.linkLost(e)
            if (permit.submitted) null else false
        } finally {
            gate.finish(key, permit)
        }
    }

    /** SENT once the box reads empty. The same text still there gets Enter once more, never a third. */
    private suspend fun confirmSent(
        key: Pair<String, String>, shown: Pane, shownText: String, allowed: () -> Boolean, port: Port,
    ): Outcome {
        repeat(2) { attempt ->
            var still: Pair<Pane, String>? = null
            repeat(CONFIRM_READS) {
                port.pause(SETTLE_MS)
                val after = readOrNull { port.viewport(shown.id) }
                val read = readOrNull { port.pane(shown.id) }
                if (emptyBox(read ?: shown, after, display = true)) return Outcome.SENT
                // A second Enter needs the pane read too: without it nothing says who is there.
                val pane = read ?: run { still = null; return@repeat }
                still = after?.takeIf { screen ->
                    val live = answerable(screen, pane.agent, shownText)
                    sameKeyOccupant(shown, pane) && (pane.scrollOffset ?: 0) == 0 &&
                        effectiveStatus(pane, live).let { it == Status.IDLE || it == Status.DONE } &&
                        detectPrompt(forPhone(live), false, pane.agent) == null && !hasRealDialogSignal(live, pane.agent) &&
                        dismissibleUsageFrame(pane.agent, screen) == null &&
                        paneDraftOf(screen, pane.agent)?.let { it.bounded && !it.menu && sameShownDraft(shownText, it.text) } == true &&
                        !harnessSuggestionShown(screen, pane.agent)
                }?.let { pane to it }
            }
            val again = still
            if (attempt > 0 || again == null || keyOnTap(key, shown, "enter", again.second, allowed, port) != true) return Outcome.UNCERTAIN
        }
        return Outcome.UNCERTAIN
    }

    /**
     * Presses a few Backspaces ([CLEAR_PROBE]) and reads the box again, then as many as are left; up to
     * [MAX_CLEAR_ROUNDS] rounds, each only while the box still shows a strict start of the text the
     * last round saw (some Backspaces were dropped), so no text that was never shown is deleted.
     * Never presses Enter.
     */
    suspend fun clear(server: String, shown: Pane, shownText: String, allowed: () -> Boolean, port: Port): Outcome {
        val key = draftClearKey(shown.agent) ?: return Outcome.REFUSED
        return guarded(server, shown, shownText, allowed, port) { _, draft, _ ->
            // A suggestion list may be part of the box's buffer: nothing is typed then.
            if (draft.menu) return@guarded Outcome.NOT_SENDABLE
            if (key == "ctrl+u") return@guarded clearLine(server, shown, draft, allowed, port)
            var left = shownText
            var pressed = false
            for (round in 1..MAX_CLEAR_ROUNDS) {
                // First a few, read back; then the rest, once they removed what was expected.
                val count = (if (round == 1) minOf(left.length, CLEAR_PROBE) else left.length).coerceIn(1, MAX_KEYS_PER_ROUND)
                val permit = gate.open(server to shown.id, WritePermit(allowed))
                    ?: return@guarded if (pressed) Outcome.UNCERTAIN else Outcome.REFUSED
                try {
                    if (!allowed()) return@guarded if (pressed) Outcome.UNCERTAIN else Outcome.REFUSED
                    // 2.2.8 (Codex's VM tests): the box is read once more, with the permit open, right
                    // before the keys, and must still hold what is left of the shown draft.
                    val viewport = verifiedViewport(shown, left, port)
                        ?: return@guarded if (pressed) Outcome.UNCERTAIN else Outcome.CHANGED
                    if (!port.checkedKeys(shown.id, List(count) { "backspace" }, viewport, permit))
                        return@guarded if (pressed) Outcome.UNCERTAIN else Outcome.CHANGED
                    pressed = true
                } catch (e: WriteRevoked) {
                    return@guarded if (pressed) Outcome.UNCERTAIN else Outcome.REFUSED
                } catch (c: CancellationException) {
                    if (pressed || permit.submitted) return@guarded Outcome.UNCERTAIN
                    throw c
                } catch (e: Exception) {
                    if (e is LinkDown) port.linkLost(e)
                    return@guarded if (pressed || permit.submitted) Outcome.UNCERTAIN else Outcome.REFUSED
                } finally {
                    gate.finish(server to shown.id, permit)
                }
                port.pause(SETTLE_MS)
                val fresh = readOrNull { port.pane(shown.id) }
                val after = readOrNull { port.viewport(shown.id) }
                if (fresh == null || !sameKeyOccupant(shown, fresh) || (fresh.scrollOffset ?: 0) != 0) return@guarded Outcome.UNCERTAIN
                if (after == null) return@guarded Outcome.UNCERTAIN
                val dialogNow = hasRealDialogSignal(after, fresh.agent) || detectPrompt(forPhone(after), fresh.status == Status.NEEDS_YOU, fresh.agent) != null
                if (dialogNow) return@guarded Outcome.UNCERTAIN
                if (fresh.status == Status.UNKNOWN) return@guarded Outcome.UNCERTAIN
                if (emptyBox(fresh, after)) return@guarded Outcome.CLEARED
                val effStatus = effectiveStatus(fresh, after)
                if (effStatus != Status.IDLE && effStatus != Status.WORKING && effStatus != Status.DONE) return@guarded Outcome.UNCERTAIN
                val still = draftOn(fresh, after) ?: return@guarded Outcome.UNCERTAIN
                // Backspace from the end leaves the start of what was there, shorter by at most the
                // keys sent (fewer if some were dropped). Anything else (the cursor mid-text, text
                // that was never shown, more deleted than sent, nothing deleted) stops it.
                // 2.1.2 (2.1.1 acceptance, D4): a round that ends at a space leaves a trailing space
                // the agent's screen doesn't show ("HD211 draft clear rc" less 8 is "HD211 draft ",
                // read back as "HD211 draft"), so the shown text alone looks one longer cut than was
                // sent. What is left is taken as [left] less k keys for the largest k in 1..count
                // whose text matches the screen once trailing whitespace is set aside on both sides:
                // the largest k assumes the fewest characters remain, so the next round never sends
                // more Backspaces than the box can hold.
                if (!still.bounded || still.menu) return@guarded Outcome.PARTIAL
                val seen = still.text.trimEnd()
                val removed = (count downTo 1).firstOrNull { it <= left.length && left.dropLast(it).trimEnd() == seen }
                    ?: return@guarded Outcome.PARTIAL
                left = left.dropLast(removed)
            }
            Outcome.PARTIAL
        }
    }

    /**
     * 2.2.8: Clear for a Ctrl+U agent: Ctrl+E then Ctrl+U on a one-row draft, in one write, then reads
     * until the box shows empty. Never Enter, never a second write.
     */
    /**
     * The last read before a Clear key: the box shows exactly [expected] (trailing spaces aside), bounded,
     * with no list under it. The host compares the same viewport immediately before the key.
     */
    private suspend fun verifiedViewport(shown: Pane, expected: String, port: Port): String? {
        val last = port.viewport(shown.id) ?: return null
        if (hasRealDialogSignal(last, shown.agent)) return null
        if (shown.status == Status.NEEDS_YOU && !isStaleBlockedStatus(shown.agent, shown.status, last)) return null
        val still = draftOn(shown, last) ?: return null
        return last.takeIf { still.bounded && !still.menu && still.text.trimEnd() == expected.trimEnd() }
    }

    private suspend fun clearLine(server: String, shown: Pane, draft: ComposerDraft, allowed: () -> Boolean, port: Port): Outcome {
        if ('\n' in draft.text) return Outcome.NOT_SENDABLE
        val permit = gate.open(server to shown.id, WritePermit(allowed)) ?: return Outcome.REFUSED
        try {
            if (!allowed()) return Outcome.REFUSED
            // 2.2.8 (Codex's VM tests): a replacement draft typed after the first read is never cleared.
            val viewport = verifiedViewport(shown, draft.text, port) ?: return Outcome.CHANGED
            if (!port.checkedKeys(shown.id, LINE_CLEAR_KEYS, viewport, permit)) return Outcome.CHANGED
        } catch (e: WriteRevoked) {
            return Outcome.REFUSED
        } catch (c: CancellationException) {
            if (permit.submitted) return Outcome.UNCERTAIN
            throw c
        } catch (e: Exception) {
            if (e is LinkDown) port.linkLost(e)
            return if (permit.submitted) Outcome.UNCERTAIN else Outcome.REFUSED
        } finally {
            gate.finish(server to shown.id, permit)
        }
        repeat(CONFIRM_READS) {
            port.pause(SETTLE_MS)
            val fresh = readOrNull { port.pane(shown.id) }
            val after = readOrNull { port.viewport(shown.id) }
            if (fresh != null && sameKeyOccupant(shown, fresh) && (fresh.scrollOffset ?: 0) == 0 &&
                after != null && !hasRealDialogSignal(after, fresh.agent) &&
                detectPrompt(forPhone(after), fresh.status == Status.NEEDS_YOU, fresh.agent) == null &&
                emptyBox(fresh, after) &&
                (fresh.status != Status.UNKNOWN)
            ) return Outcome.CLEARED
        }
        return Outcome.UNCERTAIN
    }

    private suspend fun guarded(
        server: String, shown: Pane, shownText: String, allowed: () -> Boolean, port: Port,
        act: suspend (Pane, ComposerDraft, String?) -> Outcome,
    ): Outcome {
        val key = server to shown.id
        if (!hasStableOccupant(shown) || shownText.isBlank()) return Outcome.REFUSED
        fun valid() = allowed() && !gate.isClosing(key)
        val release = dispatch.tryAcquire(key) ?: return Outcome.REFUSED
        lastChange.remove(key) // inside the lane (review r2): a second tap can't wipe the first one's note
        try {
            if (!valid()) return Outcome.REFUSED
            val fresh = port.pane(shown.id)
            if (!valid()) return Outcome.REFUSED
            val visible = port.viewport(shown.id)
            if (!valid() || !ready(shown, fresh, visible)) return Outcome.REFUSED
            val now = draftOn(fresh!!, visible) ?: return if (emptyBox(fresh, visible)) changed(key, shownText, null) else Outcome.REFUSED
            if (!now.bounded) return Outcome.REFUSED
            if (!sameDraftText(now.text, shownText)) return changed(key, shownText, now.text)
            // The occupant may have been replaced while the screen was read.
            val last = port.pane(shown.id)
            if (!valid() || !ready(shown, last, visible)) return Outcome.REFUSED
            return act(last!!, now, visible)
        } catch (c: CancellationException) {
            throw c
        } catch (_: ConnectionChanged) {
            return Outcome.REFUSED
        } catch (_: Exception) {
            return Outcome.REFUSED
        } finally {
            release()
        }
    }
}

/**
 * True when a raw [Status.NEEDS_YOU] is left over and [visible] asks nothing. 2.3.0 (the user: "a command that won't send because
 * it claims it is asking a question"): herdr can keep an OpenCode pane blocked after a dismissed or failed turn (and after
 * /new). Its question and permission dialogs take the input box's place, so a box on screen, empty or typed in, means there
 * is no question.
 */
/** An agent whose own screen is the only place its questions can be: no other session, bridge or app pane. */
internal fun plainComposerAgent(agent: String?): Boolean = agent?.lowercase() !in
    setOf("grok", "vibe", "opencode", "hermes", "junie", "freehand") && !isOpenCode(agent)

internal fun isStaleBlockedStatus(agent: String?, status: Status?, visible: String?): Boolean =
    isVibeStuckDraftStatusOverride(agent, status, visible) ||
        status == Status.NEEDS_YOU && isOpenCode(agent) && !visible.isNullOrBlank() && !openCodeBackgroundDrawer(agent, visible) &&
        (openCodeComposerEmpty(visible) || openCodeComposerDraft(visible) != null) &&
        detectPrompt(forPhone(visible), true, agent) == null ||
        // hd236-gone-elsewhere: herdr can keep any other pane blocked after the question was answered elsewhere. A
        // full, settled screen that shows an empty composer and no dialog asks nothing, whatever the raw status says.
        // Agents whose questions can live outside this screen (Grok's other sessions, Hermes, the app-like panes)
        // keep their own rules.
        status == Status.NEEDS_YOU && plainComposerAgent(agent) && !visible.isNullOrBlank() && paneBoxEmpty(visible, agent) &&
        !hasRealDialogSignal(visible, agent) && !visiblyWorking(agent, visible) &&
        detectPrompt(forPhone(visible), true, agent) == null

/** True when raw [Status.NEEDS_YOU] on a Vibe pane represents a proven stuck composer draft with no dialog/usage frame. */
internal fun isVibeStuckDraftStatusOverride(agent: String?, status: Status?, visible: String?): Boolean =
    status == Status.NEEDS_YOU && agent.equals("vibe", ignoreCase = true) && !visible.isNullOrBlank() &&
        !hasRealDialogSignal(visible, agent) &&
        vibeComposerDraft(visible) != null &&
        detectPrompt(forPhone(visible), true, agent) == null &&
        dismissibleUsageFrame(agent, visible) == null

/** The bottom edge of Grok's input box, both corners: a plain rule in the transcript is not one. */
private val GROK_BOX_BOTTOM = Regex("""^\s*╰─.*╯\s*$""")
private val GROK_SUGGESTION_FOOTER = Regex("""^\s*Tab/→:accept suggestion\b""")

/**
 * The box shows the harness's own suggested message, which Enter would not send until Tab accepts it. Only Grok says so:
 * its footer, the last row, right under the input box, reads "Tab/→:accept suggestion" (typed text gets "Enter:send").
 */
internal fun harnessSuggestionShown(screen: String, agent: String?): Boolean {
    if (!agent.equals("grok", true)) return false
    val rows = stripAnsi(screen).lines().filter { it.isNotBlank() }
    return rows.size > 1 && GROK_SUGGESTION_FOOTER.containsMatchIn(rows.last()) && GROK_BOX_BOTTOM.containsMatchIn(rows[rows.size - 2])
}

/**
 * How many user messages in an agent's log say [text] (2.3.6, hd236-drafts A). The log is what
 * proves a draft went: a wrapped draft lands as one record whose rows break at other words, so the
 * words are compared ([sameDraftText]) rather than the exact characters. Counted, not merely present,
 * because the user may have sent the same words twice on purpose.
 */
internal fun logSends(items: List<com.billmongan.herdrdroid.transcript.Item>, text: String): Int {
    val want = text.trim()
    if (want.isEmpty()) return 0
    return items.count { it is com.billmongan.herdrdroid.transcript.UserItem && !it.sending && sameDraftText(it.text, want) }
}

/** What the chat says after Send draft or Clear draft (2.1.0). */
internal fun draftOutcomeText(outcome: PaneDraftAction.Outcome, agent: String, clear: Boolean, change: String? = null): String = when (outcome) {
    PaneDraftAction.Outcome.SENT -> "Draft sent to $agent."
    PaneDraftAction.Outcome.CLEARED -> "Draft cleared from $agent's input box."
    // 2.2.15: says what changed; when the draft itself reads the same, says that nothing was typed and to try again.
    PaneDraftAction.Outcome.CHANGED -> when (change) {
        null -> "${if (clear) "Not cleared" else "Not sent"}: the draft changed at the computer. Nothing was typed. Check the new text and try again."
        DRAFT_UNCHANGED -> "${if (clear) "Not cleared" else "Not sent"}: the draft is unchanged, but the computer's last check of $agent's input box didn't pass (the screen moved, or it couldn't be checked there). Nothing was typed. Try again; if this repeats, use the terminal view."
        else -> "${if (clear) "Not cleared" else "Not sent"}: the draft changed at the computer ($change). Nothing was typed. Check the new text and try again."
    }
    PaneDraftAction.Outcome.REFUSED ->
        "${if (clear) "Not cleared" else "Not sent"}: $agent isn't ready (a question, a scrolled-back screen, another send, or a screen that couldn't be read). Nothing was typed."
    PaneDraftAction.Outcome.PARTIAL ->
        "Some of the draft is still in $agent's input box (the cursor may not have been at the end). Enter was not pressed. Clear the rest in Terminal."
    PaneDraftAction.Outcome.NOT_SENDABLE ->
        if (clear) "Not cleared: a command or suggestion list shows in $agent's input box. Nothing was typed. Close it at the computer first."
        else "Not sent: Enter could pick a highlighted command or suggestion instead, or $agent isn't idle. Nothing was typed."
    PaneDraftAction.Outcome.UNCERTAIN ->
        if (clear) "Backspace was pressed, but the app couldn't confirm that $agent's input box is empty. Enter was not pressed. Check Terminal."
        else "The app pressed Enter. Check the chat before trying again."
}

/**
 * Why a tap on Send draft waits rather than typing at once for [draft], or null (2.1.0; the wording since 2.3.6, when
 * the card's Send stopped being greyed out for these). Enter in a box that shows a command or suggestion list, or whose
 * draft starts a command ("/", "!") or ends in a "/" or "@" word, may pick the highlighted entry (a /clear, say)
 * rather than send the text, and only an idle agent gets it, as with a relayed prompt. The action itself still stops
 * for good on the first two, so nothing runs the wrong thing; a busy pane is waited out. 2.2.20: the lost-Enter watch
 * gives the text the app [sent]; a box that holds exactly that goes also when it ends in a path the app wrote
 * ([LostEnter.typedPath]).
 */
internal fun draftSendBlock(draft: ComposerDraft, status: Status?, agent: String, sent: String? = null): String? {
    val own = sent?.takeIf { LostEnter.typedPath(it) && LostEnter.same(it, draft.text) }
    val text = (own ?: draft.text).trim()
    val last = text.split(Regex("""\s+""")).lastOrNull().orEmpty()
    val path = own != null && "/.herdrdroid/" in last
    return when {
        // 2.3.6: these say why a tap waits, not why the button is grey; the card keeps Send tappable and the app takes
        // the tap at once, then waits out what passes by itself.
        draft.partial -> "Sending waits: the box holds more rows than the screen shows, so the app reads it again. You can also send it at the computer."
        draft.menu || !path && (text.startsWith("/") || text.startsWith("!") || last.startsWith("/") || last.startsWith("@")) ->
            "Sending waits: Enter could pick a highlighted command or suggestion instead. Finish it, or clear the draft."
        status != Status.IDLE && status != Status.DONE -> "Sending waits until $agent is idle."
        else -> null
    }
}
