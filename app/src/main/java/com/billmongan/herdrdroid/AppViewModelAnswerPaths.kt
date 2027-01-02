package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardScreenDigest
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.openCodeQuestionEditing

/** 2.3.24: the first look after a key goes at once, then about 50, 100, 200, 300 ms. */
internal fun lookBackoff(attempt: Int): Long = when (attempt) {
    0 -> 0L
    1 -> 50L
    2 -> 100L
    3 -> 200L
    else -> 300L
}

    /**
     * 2.2.12 (card hd2212-omp-ask-fix): Cancel on Oh My Pi's Ask. Its first Esc may only hand the keys to the
     * composer, so Esc goes, a fresh read follows, and the second Esc goes only when the same Ask is still
     * drawn, the highlight was on it before and is gone now (the composer holds the keys), and the pane is not
     * working (a second Esc there would interrupt the agent). Otherwise the card says to tap Cancel again.
     */
internal fun AppViewModel.cancelOmpAsk(target: AppViewModel.CardTarget?, prompt: Prompt, choice: Choice, feedback: ((String) -> Unit)?) {
        val asked = prompt.ompAsk ?: return
        fun same(a: Prompt, b: Prompt) = b.ompAsk?.questions == asked.questions && !b.terminalReview
        var guard: CardGuard? = null
        answerCardInput(target, prompt, choice.label, onGuard = { guard = it }, feedback = feedback) { h, t, fresh ->
            if (choice !in fresh.choices) return@answerCardInput false
            val id = t.pane.id
            val focused = fresh.selected != null || fresh.ompAsk?.onSubmit == true
            sendCheckedCardInput(h, t.server, id, fresh, CardInput.Keys(listOf("esc")), guard, t.connection, remembered = false)
            // 2.3.24: look at once, then keep looking (a short backoff) until the Ask is really gone or the
            // composer really holds the keys. A read that could not tell (a blank screen, a changed dialog) is
            // not proof either way, so it is tried again.
            var gone = false
            var decided = false
            var refused = false
            for (n in 0..answerRereads + 2) {
                submitReceiptPause(lookBackoff(n))
                if (locked || !t.isCurrent(h)) return@answerCardInput true
                val next = t.freshAnswerGuarded(h, prompt, fits = ::same, onGone = { gone = true })
                if (next == null) {
                    if (gone) {
                        decided = true
                        break
                    }
                    continue
                }
                val live = next.first
                // A second Esc only on a successful read of the same occupant that shows the pane not working.
                val quiet = h.cardPaneGuarded(id, t.connection)?.first?.let { p2 ->
                    t.pane.sameCardOccupant(p2) && p2.status in setOf(Status.IDLE, Status.NEEDS_YOU, Status.DONE) } == true
                val working = !quiet
                val composerHolds = focused && live.selected == null && live.ompAsk?.onSubmit != true
                if (!composerHolds) {
                    if (live.ompAsk != null) continue // the Ask is still there; wait it out
                    decided = true
                    break
                }
                if (working) {
                    val why = "Ask still open; tap Cancel again when omp is idle"
                    flash(why); feedback?.invoke(why)
                    refused = true
                    break
                }
                sendCheckedCardInput(h, t.server, id, live, CardInput.Keys(listOf("esc")), next.second, t.connection, remembered = false)
                decided = true
                break
            }
            if (!decided && !refused) {
                val why = "Ask still open; tap Cancel again when omp is idle"
                flash(why); feedback?.invoke(why)
            }
            true
        }
    }


    /**
     * Types [text] as the answer to OpenCode's question [fresh] (2.1.2): its "Type your own answer"
     * digit opens the answer row, a fresh read [reread] must show that row open for the same
     * question, and only then the text goes in with Enter. False when nothing could be typed (the
     * digit may then have opened the row; the text never goes anywhere else).
     */
internal suspend fun AppViewModel.typeOpenCodeCustom(h: Herdr, paneId: String, fresh: Prompt, text: String, connection: Any?,
        /** 2.2.7 (Grok's review): from a card, the digit and the text each go under the check of the read before them. */
        card: Pair<AppViewModel.CardTarget, CardGuard?>? = null,
        spent: () -> Unit = {},
        reread: suspend () -> String?): Boolean {
        val digit = fresh.openCodeCustom ?: return false
        val answer = text.trim()
        if (answer.isEmpty() || answer.any { it == '\n' || it == '\r' } || fresh.openCodeQuestionFrame == null) return false
        var textGuard: CardGuard? = null
        var opened = false
        val wanted = fresh.question.filterNot(Char::isWhitespace)
        if (card != null) {
            val (t, guard) = card
            sendCheckedCardInput(h, t.server, paneId, fresh, CardInput.Keys(listOf(digit)), guard, t.connection, remembered = false)
            // 2.3.24: look at once, then a short backoff, until the row is open for this very question. The first
            // read can be the old frame, so a screen that is not open yet is looked at again, not refused.
            for (n in 0..answerRereads + 2) {
                submitReceiptPause(lookBackoff(n))
                if (locked || !t.isCurrent(h)) return false
                // The pane record and the live screen in one command when the link supports it; a null read is retried.
                val read = h.cardRead(paneId, t.connection) ?: continue
                val (live, occupant) = read.pane to read.occupant
                if (!t.pane.sameCardOccupant(live)) return false
                val raw = (read.viewport ?: h.readStyledViewport(paneId, t.connection)).takeUnless { it.isBlank() } ?: continue
                val open = com.billmongan.herdrdroid.herdr.openCodeQuestionEditing(raw)
                if (open != null && open.filterNot(Char::isWhitespace) == wanted) {
                    textGuard = occupant?.let { CardGuard(it, cardScreenDigest(raw, live.agent)) }
                    opened = true
                    break
                }
            }
        } else {
            h.sendKeys(paneId, digit, expectedConnection = connection)
            for (n in 0..answerRereads + 2) {
                submitReceiptPause(lookBackoff(n))
                val raw = runCatching { reread() }.getOrNull()?.takeUnless { it.isBlank() } ?: continue
                val open = com.billmongan.herdrdroid.herdr.openCodeQuestionEditing(raw)
                if (open != null && open.filterNot(Char::isWhitespace) == wanted) {
                    opened = true
                    break
                }
            }
        }
        if (!opened) {
            DiagLog.log("answer", "$paneId: OpenCode's answer row didn't open for the same question; nothing typed")
            return false
        }
        if (card != null) sendSpendingEnter(h, card.first.server, paneId, fresh, textGuard, card.first.connection, spent,
            CardInput.Text(answer, enter = true))
        else h.typeAndEnter(paneId, answer, connection)
        return true
    }

