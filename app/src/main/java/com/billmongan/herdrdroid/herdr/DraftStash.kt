package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 2.2.17 (the user, 2026-12-10: "never type over a draft"). A message the send guard held because a
 * draft sits in the pane's input box is not typed over it. When the held send times out and the
 * draft has been unchanged long enough ([STABLE_MS], never while someone is typing), the draft is
 * stashed around the send, the way the desktop pane-send helper does it: the text is saved to app
 * storage first, the box is cleared with the agent's own clear keys, the message is sent, and the
 * draft is typed back and read back. A draft over [MAX_CHARS], a multi-line draft in an agent with
 * no safe paste, or a box that reads as someone else's text is never stashed: the send keeps
 * waiting, as is a draft that holds a paste label (the folded text is not on the screen). A restore that fails or reads back different is reported, with the saved copy kept.
 *
 * The per-agent clear keys are the app's own findings ([draftClearKey], [LINE_CLEAR_KEYS]); the
 * paste set is the desktop's. Everything here is a decision over a [Port], so the red tests run on
 * a fake clock and a fake key sink.
 */
internal object DraftStash {
    /** How long a draft must be unchanged before it may be stashed (one place, the user's "about 20 s"). */
    const val STABLE_MS = 20_000L

    /** One retry window. A reconnect or an edit starts the clock again, even on the first read. */
    class Observation {
        private var previous: String? = null
        private var client: Any? = null
        private var since = 0L

        fun observe(text: String?, connection: Any?, now: Long = HeldSendRetry.monotonicMillis()): Long {
            if (text == null || text != previous || connection !== client) since = now
            previous = text
            client = connection
            return now - since
        }
    }

    /** Never stash a draft longer than this (the desktop's ceiling). */
    const val MAX_CHARS = 4_000

    /** Clear rounds, each re-reading the box first, as Clear draft does. */
    const val MAX_CLEAR_ROUNDS = 4

    /** Extra Backspaces after the draft's length, for a box that reads a little short. */
    const val CLEAR_EXTRA_KEYS = 8

    private const val SETTLE_MS = 600L

    /** Agents that take a multi-line draft back as one bracketed paste (desktop finding). */
    val PASTE_OK = setOf(
        "claude", "codex", "grok", "agy", "copilot", "opencode", "pi", "omp", "freehand", "junie", "muse", "kiro",
    )

    /** Agents that take a multi-line draft back as raw newlines (Vibe's Ctrl+J inserts a newline). */
    val TYPED_NEWLINES_OK = setOf("vibe")

    sealed interface Outcome {
        /** The draft changed inside [STABLE_MS]: nothing was typed, the send keeps waiting. */
        data object NotStable : Outcome

        /** No draft (an empty box, a placeholder, or ghost text): nothing to stash. */
        data object NoDraft : Outcome

        /** Too long, no safe paste, or the box could not be cleared: nothing sent, [saved] kept when there is one. */
        data class Failed(val saved: String?) : Outcome

        /** The message went (or not) and the draft was typed back; [restored] is false when it reads different. */
        data class Sent(val sent: Boolean, val restored: Boolean, val saved: String) : Outcome
    }

    /** The box and the storage a stash acts on, so tests can fake the clock and the key sink. */
    interface Port {
        /** Press [keys] in the box; false when the write failed. */
        suspend fun keys(keys: List<String>): Boolean

        /** Type [text] (already bracketed when the agent needs it); false when the write failed. */
        suspend fun type(text: String): Boolean

        /** The box's exact text now, or null when it can't be read. */
        suspend fun text(): String?

        /** Let the agent redraw before the next read. */
        suspend fun pause(ms: Long)

        /** Save [text] to app storage; its key or path, or null when it couldn't be saved. */
        suspend fun save(text: String): String?
    }

    /**
     * Stash [draft] around [send]. [stableMs] is how long the draft has been unchanged. Nothing is
     * typed unless the draft is bounded, not a menu, unchanged for [STABLE_MS], and safe to restore.
     */
    suspend fun stashAround(
        agent: String,
        draft: ComposerDraft?,
        stableMs: Long,
        port: Port,
        onRestored: (String) -> Unit = {},
        send: suspend () -> Unit,
    ): Outcome {
        val text = draft?.text.orEmpty()
        if (draft == null || text.isBlank() || draft.menu || !draft.bounded) return Outcome.NoDraft
        if (stableMs < STABLE_MS) return Outcome.NotStable
        if (!clearableDraft(agent, draft) || text.length > MAX_CHARS) return Outcome.Failed(null)
        // 2.2.20: a paste label is all the screen shows of a folded paste. Saving, clearing and typing it back would
        // destroy the real text and leave the label behind as plain text, so such a draft is never stashed.
        if (hasPasteLabel(text)) return Outcome.Failed(null)
        val name = agent.lowercase()
        if ('\n' in text && name !in PASTE_OK && name !in TYPED_NEWLINES_OK) return Outcome.Failed(null)
        val saved = port.save(text) ?: return Outcome.Failed(null)
        val cleared = try {
            clear(agent, text, port)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
        if (!cleared) return Outcome.Failed(saved)
        var uncertain: DeliveryUncertain? = null
        val sent = try {
            send()
            true
        } catch (e: DeliveryUncertain) {
            uncertain = e
            false
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
        val restored = try {
            restore(agent, text, port)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        }
        // Restore first, then propagate uncertainty so the retry loop cannot submit twice.
        if (restored) onRestored(saved)
        uncertain?.let { throw it }
        return Outcome.Sent(sent, restored, saved)
    }

    /**
     * Empty the box with the agent's own clear keys, re-reading first each round. Only ever
     * deletes: a box that reads as anything but the start of the saved draft (the user typed) stops it.
     */
    private suspend fun clear(agent: String, text: String, port: Port): Boolean {
        val key = draftClearKey(agent) ?: return false
        val want = text.trimEnd()
        for (_round in 1..MAX_CLEAR_ROUNDS) {
            val current = port.text() ?: return false
            if (current.isEmpty()) return true
            if ((_round == 1 && current != text) || !want.startsWith(current.trimEnd())) return false
            val keys = if (key == "ctrl+u") LINE_CLEAR_KEYS else List(text.length + CLEAR_EXTRA_KEYS) { "backspace" }
            if (!port.keys(keys)) return false
            port.pause(SETTLE_MS)
        }
        return port.text()?.isEmpty() == true
    }

    /** Type the saved draft back into the empty box and read it back. Never overwrites other text. */
    private suspend fun restore(agent: String, text: String, port: Port): Boolean {
        val current = port.text() ?: return false
        if (current.isNotEmpty()) return text == current
        if (!port.type(bracketed(agent, text))) return false
        port.pause(SETTLE_MS)
        return port.text() == text
    }

    /** [text] as one bracketed paste for the agents that take it, raw for the others. */
    private fun bracketed(agent: String, text: String): String =
        if ('\n' in text && agent.lowercase() in PASTE_OK) "\u001B[200~$text\u001B[201~" else text
}

/**
 * The app's [DraftStash.Port] over a live herdr connection: keys and text go to the pane, the box
 * is read back with its styles, and [save] hands the text to the app's storage.
 */
internal class HerdrDraftStashPort(
    private val h: Herdr,
    private val paneId: String,
    private val agent: String,
    private val connection: Any,
    private val allowed: (Pane, String) -> Boolean,
    private val save: suspend (String) -> String?,
) : DraftStash.Port {
    override suspend fun keys(keys: List<String>): Boolean = try {
        h.sendKeys(paneId, *keys.toTypedArray(), expectedConnection = connection)
        true
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        false
    }

    override suspend fun type(text: String): Boolean = try {
        h.sendText(paneId, text, expectedConnection = connection)
        true
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        false
    }

    override suspend fun text(): String? = try {
        val screen = h.readStyledViewport(paneId, connection)
        val fresh = h.cardPane(paneId, connection)
        val draft = paneDraftOf(screen, agent)
        when {
            fresh == null || !allowed(fresh, screen) -> null
            draft != null -> draft.text.takeIf { draft.bounded && clearableDraft(agent, draft) }
            paneBoxEmpty(screen, agent) -> ""
            else -> null
        }
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    override suspend fun pause(ms: Long) = delay(ms)
    // `save.invoke`, not `save(text)`: that resolves to this very function and never returns (2.2.33).
    override suspend fun save(text: String): String? = save.invoke(text)
}
